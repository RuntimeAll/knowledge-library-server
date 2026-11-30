package com.ruoyi.knowledge.review;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.alibaba.fastjson2.JSON;
import com.ruoyi.common.core.domain.entity.SysUser;
import com.ruoyi.common.core.domain.model.LoginUser;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.domain.KbQuestion;
import com.ruoyi.knowledge.domain.KbSource;
import com.ruoyi.knowledge.domain.KbSourceAttachment;
import com.ruoyi.knowledge.html.HtmlMetadata;
import com.ruoyi.knowledge.html.KbHtmlCodec;
import com.ruoyi.knowledge.importing.KbRecordHtmlConverter;
import com.ruoyi.knowledge.importing.dto.KbRecordsRequest;
import com.ruoyi.knowledge.mapper.KbReviewMapper;
import com.ruoyi.knowledge.mapper.KbQuestionMapper;
import com.ruoyi.knowledge.mapper.KbSourceMapper;
import com.ruoyi.knowledge.storage.IKbAssetService;
import com.ruoyi.knowledge.storage.domain.KbAsset;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

class KbManualGranularityReviewTest {
    private static final String ORIGINAL_SHA = "a".repeat(64);
    @TempDir Path directory;
    private final KbSourceMapper sources = mock(KbSourceMapper.class);
    private final IKbAssetService assets = mock(IKbAssetService.class);
    private final KbSource source = new KbSource();
    private final KbAsset diagram = new KbAsset();
    private final KbRecordHtmlConverter converter = new KbRecordHtmlConverter();
    private final KbHtmlCodec codec = new KbHtmlCodec();
    private KbReviewLedger ledger;
    private KbManualGranularityReview service;
    private KbReviewProofs proofs;

    @BeforeEach void setup() {
        var user = new SysUser();
        user.setUserId(3L);
        user.setUserName("admin-test");
        var principal = new LoginUser(3L, null, user, Set.of());
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(principal, null));
        source.setRowVersion(4L);
        var attachment = new KbSourceAttachment();
        attachment.setRole("ORIGINAL");
        attachment.setAssetId(20L);
        when(sources.selectById(10L)).thenReturn(source);
        when(sources.selectAttachments(10L)).thenReturn(List.of(attachment));
        var original = new KbAsset();
        original.setSha256(ORIGINAL_SHA);
        when(assets.requireOriginal(20L)).thenReturn(original);
        diagram.setPurpose("QUESTION_IMAGE");
        diagram.setContentType("image/png");
        diagram.setSha256("b".repeat(64));
        when(assets.requireReady(30L)).thenReturn(diagram);
        ledger = new KbReviewLedger(directory.toString());
        var gate = new KbReviewGate();
        service = new KbManualGranularityReview(ledger, gate, sources, assets, converter, codec);
        proofs = new KbReviewProofs(ledger, gate, mock(KbReviewMapper.class), mock(KbQuestionMapper.class),
                mock(KbCandidateProxy.class), converter, codec);
        proofs.setManualReview(service);
    }

    @AfterEach void close() throws Exception {
        SecurityContextHolder.clearContext();
        if (ledger != null) { ledger.close(); }
    }

    @Test void previewGrantAndRealConverterPreserveExactOriginalGroup() {
        var record = record("35", null);
        var preview = service.review(request(record, null, "核对原页"));
        assertNull(preview.exception());
        assertNull(ledger.exception("manual-fixture"));
        assertEquals(List.of(new ReviewModels.ManualImage("30", "b".repeat(64))), preview.evidence().images());
        var grant = request(record, preview.candidateHash(), "核对原页");
        var receipt = service.review(grant).exception();
        assertEquals(receipt, service.review(grant).exception());
        var doc = converter.convert(new KbRecordsRequest(KbRecordsRequest.SCHEMA, "manual-test", 10L, "fixture",
                List.of(record("35", receipt.exceptionId())), List.of()));
        var parsed = codec.readArticle(codec.readArticles(doc).get(0));
        assertEquals(receipt.articleHash(), parsed.candidateArticleHash());
        var input = new KbQuestion();
        input.setQuestionType("CALCULATION");
        input.setStemHtml(codec.sanitize(parsed.stem()));
        input.setAnswerHtml(codec.sanitize(parsed.answer()));
        input.setAssetIds(List.of(30L));
        input.setCreateBy("admin-test");
        input.setImportSourceId(10L);
        input.setImportClientKey(parsed.clientKey());
        input.setCandidateArticleHash(parsed.candidateArticleHash());
        input.setGranularityExceptionId(receipt.exceptionId());
        assertDoesNotThrow(() -> proofs.validateNewUnit(input));
        input.setCreateBy("admin-test-2");
        assertThrows(ServiceException.class, () -> proofs.validateNewUnit(input));
        input.setCreateBy("admin-test");
        input.setImportSourceId(11L);
        assertThrows(ServiceException.class, () -> proofs.validateNewUnit(input));
        input.setImportSourceId(10L);
        diagram.setSha256("d".repeat(64));
        assertThrows(ServiceException.class, () -> proofs.validateNewUnit(input));
    }

    @Test void wrongEvidenceIncompleteAnswerAndStaleCandidateAreRejected() {
        var record = record("35", null);
        var badSource = new ReviewModels.ManualExceptionRequest("manual-fixture", "核对原页", 10L, 21L,
                ORIGINAL_SHA, 3, "三、计算第2题", null, record);
        assertThrows(ServiceException.class, () -> service.review(badSource));
        var badSha = new ReviewModels.ManualExceptionRequest("manual-fixture", "核对原页", 10L, 20L,
                "e".repeat(64), 3, "三、计算第2题", null, record);
        assertThrows(ServiceException.class, () -> service.review(badSha));
        assertThrows(ServiceException.class, () -> service.review(request(record(null, null), null, "核对原页")));
        var preview = service.review(request(record, null, "核对原页"));
        assertThrows(ServiceException.class,
                () -> service.review(request(record("34", null), preview.candidateHash(), "核对原页")));
        source.setRowVersion(5L);
        assertThrows(ServiceException.class, () -> service.review(request(record, preview.candidateHash(), "核对原页")));
        assertNull(ledger.exception("manual-fixture"));
    }

    @Test void existingReceiptCannotBeReboundToDifferentReasonOrBody() {
        var record = record("35", null);
        var digest = service.review(request(record, null, "核对原页")).candidateHash();
        assertNotNull(service.review(request(record, digest, "核对原页")).exception());
        assertThrows(ServiceException.class, () -> service.review(request(record, digest, "修改理由")));
        assertThrows(ServiceException.class, () -> service.review(request(record("36", null), digest, "核对原页")));
    }

    @Test void firstSourceCompletionMustUseTheReviewedOriginal() {
        var request = request(record("35", null), null, "核对原页");
        var proof = service.review(request(request.record(), service.review(request).candidateHash(), "核对原页")).exception();
        var mapper = mock(KbReviewMapper.class);
        var question = new KbQuestion();
        question.setId(99L);
        question.setStemHash("c".repeat(64));
        var occurrence = new com.ruoyi.knowledge.domain.KbOccurrence();
        occurrence.setId(81L);
        occurrence.setSourceId(10L);
        occurrence.setMatchStatus("VERIFIED");
        occurrence.setMatchedStemHash(question.getStemHash());
        occurrence.setQuestionNo("三、计算第2题");
        occurrence.setPageFrom(3);
        when(mapper.candidateOccurrences(99L, "10")).thenReturn(List.of(occurrence));
        String sourceStamp = JSON.toJSONString(List.of("READY", ORIGINAL_SHA, 10, "ORIGINAL"));
        var originalA = new ReviewModels.Fact("SOURCE_ASSET", "10:20", sourceStamp);
        var originalB = new ReviewModels.Fact("SOURCE_ASSET", "10:21", sourceStamp);
        var oldOccurrence = new ReviewModels.Fact("OCCURRENCE", "81", "[0,10,\"UNVERIFIED\",null]");
        var nextOccurrence = new ReviewModels.Fact("OCCURRENCE", "81",
                JSON.toJSONString(List.of(1, 10, "VERIFIED", question.getStemHash())));
        var binding = new ReviewModels.ImportBinding("binding", "key", "admin-test", "request", "99", "0", "content",
                List.of(originalA, originalB, oldOccurrence), proof.exceptionId(), null);
        String evidenceStamp = JSON.toJSONString(List.of("READY", ORIGINAL_SHA, 10));
        var facts = new KbReviewCandidateBinding(mapper);
        occurrence.setEvidenceAssetId(21L);
        assertFalse(facts.factsMatch(binding, proof, question, List.of(originalA, originalB, nextOccurrence,
                new ReviewModels.Fact("EVIDENCE_ASSET", "21", evidenceStamp))));
        occurrence.setEvidenceAssetId(20L);
        assertTrue(facts.factsMatch(binding, proof, question, List.of(originalA, originalB, nextOccurrence,
                new ReviewModels.Fact("EVIDENCE_ASSET", "20", evidenceStamp))));
    }

    @Test void oldSerializedProofHasNoNewFieldOrFingerprintChange() {
        var legacy = new ReviewModels.GranularityException("legacy", "legacy", null, null, "client-key", null,
                "content-hash", 2, "PRD010-QUALITY-1", "teacher", "reason", null, null, null, "request-hash", null);
        String encoded = JSON.toJSONString(legacy);
        assertFalse(encoded.contains("manualEvidence"));
        assertEquals(encoded, JSON.toJSONString(JSON.parseObject(encoded, ReviewModels.GranularityException.class)));
    }

    private static ReviewModels.ManualExceptionRequest request(KbRecordsRequest.Record record, String digest, String reason) {
        return new ReviewModels.ManualExceptionRequest("manual-fixture", reason, 10L, 20L,
                ORIGINAL_SHA, 3, "三、计算第2题", digest, record);
    }

    private static KbRecordsRequest.Record record(String answer, String exceptionId) {
        var meta = new HtmlMetadata("看图列式", "MATH", "CALCULATION", "MEDIUM", List.of(90L), null,
                null, null, null, null, "EXERCISE", "STRUCTURED", "GROUP", null, null);
        return new KbRecordsRequest.Record("manual-fixture-record", "create", null, null, null, meta,
                "看图列式。", null, null, null, null, null, 2,
                List.of(new KbRecordsRequest.Item("1", null,
                        "<p><img src=\"kb-asset:30\" data-asset-id=\"30\" alt=\"线段图\"></p>", "135", null, "81＋54", null),
                        new KbRecordsRequest.Item("2", "245÷7", null, answer, null, null, null)),
                null, null, null, exceptionId, null);
    }
}
