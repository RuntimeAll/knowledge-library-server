package com.ruoyi.knowledge.publication;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.ruoyi.knowledge.domain.KbQuestion;
import com.ruoyi.knowledge.mapper.KbAgentSubmissionMapper;
import com.ruoyi.knowledge.mapper.KbQuestionMapper;
import com.ruoyi.knowledge.mapper.PublicationMapper;
import com.ruoyi.knowledge.publication.PublicationModels.CheckItem;
import com.ruoyi.knowledge.publication.PublicationModels.CheckResult;
import com.ruoyi.knowledge.publication.PublicationModels.FileInput;
import com.ruoyi.knowledge.publication.PublicationModels.FrozenQuestion;
import com.ruoyi.knowledge.publication.PublicationModels.ImageInput;
import com.ruoyi.knowledge.publication.PublicationModels.Input;
import com.ruoyi.knowledge.publication.PublicationModels.ProductFact;
import com.ruoyi.knowledge.publication.PublicationModels.ProductInput;
import com.ruoyi.knowledge.publication.PublicationModels.QuestionInput;
import com.ruoyi.knowledge.publication.PublicationModels.ShareInput;
import com.ruoyi.knowledge.publication.PublicationRows.Publication;
import com.ruoyi.knowledge.review.KbPublicationReviewBridge;
import com.ruoyi.knowledge.review.KbReviewGate;
import com.ruoyi.knowledge.review.KbReviewService;
import com.ruoyi.knowledge.review.ReviewModels;
import com.ruoyi.knowledge.storage.IKbAssetService;
import com.ruoyi.knowledge.storage.domain.KbAsset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;

class PublicationCheckServiceTest {
    private static final String HASH = "a".repeat(64);

    @Test void reviewedPdfPassesAndReceiptsKeepThePartialQuestionCoverageExplicit() {
        Fixture f = new Fixture();
        CheckResult checked = f.evaluate();
        assertEquals("PASSED", checked.status);
        assertEquals("UNKNOWN", f.product.questionListStatus);
        assertEquals(0, checked.questionCount);
        assertTrue(checked.items.isEmpty());
        assertEquals(1, checked.noticeCount);
        var notice = f.support.decode(f.support.encode(checked), CheckResult.class).notices.get(0);
        assertEquals("QUESTION_LIST_NOT_LINKED", notice.code());
        assertEquals("1", notice.productId());
        assertTrue(notice.message().contains("105"));
        assertEquals(checked.dependencyHash, f.checks.evaluate(f.row, false).dependencyHash);
        verifyNoInteractions(f.bridge, f.reviews, f.questions);
    }

    @Test void bareDraftAndWrongEditionEvidenceStayBlocked() {
        Fixture f = new Fixture();
        f.product.note = "";
        assertTrue(f.evaluate().issues.stream().anyMatch(i -> "QUESTION_LIST_REQUIRED".equals(i.code())));
        f.product.note = "已逐页核实题位";
        f.product.evidenceAssetId = 3L;
        assertTrue(f.evaluate().issues.stream().anyMatch(i -> "INVALID_REFERENCE".equals(i.code())));
        f.product.evidenceAssetId = 2L;
        f.pdf.setContentType("text/html");
        assertTrue(f.evaluate().issues.stream().anyMatch(i -> "INVALID_REFERENCE".equals(i.code())));
    }

    @Test void verifiedPdfCannotBypassFrozenQuestionsOrFileMappings() {
        Fixture f = new Fixture();
        f.remote.remoteFileSize = 101L;
        assertTrue(f.evaluate().issues.stream().anyMatch(i -> "BAIDU_MAPPING_REQUIRED".equals(i.code())));
        f.remote.remoteFileSize = 100L;
        assertEquals("PASSED", f.evaluate().status);
        FrozenQuestion frozen = new FrozenQuestion(); frozen.productId = 1L; frozen.questionId = 7L; frozen.seq = 1;
        when(f.mapper.frozenQuestions(anyList())).thenReturn(List.of(frozen));
        assertTrue(f.evaluate().issues.stream().anyMatch(i -> "INVALID_REFERENCE".equals(i.code())));
    }

    @Test void missingSearchMetadataAndSourceReportNoticesWithoutMakingDraftApprovable() {
        Fixture f = new Fixture();
        f.linkQuestion(List.of(fail("KNOWLEDGE_POINT"), fail("CHAPTER")), "UNKNOWN");
        CheckResult checked = f.evaluate();
        assertEquals("PASSED", checked.status);
        var item = checked.items.get(0);
        assertEquals(Boolean.TRUE, item.publicationOnly);
        assertEquals(List.of("KNOWLEDGE_POINT", "CHAPTER", "SOURCE"), item.checks.stream()
                .filter(c -> "NOTICE".equals(c.status())).map(CheckItem::code).toList());
    }

    @Test void missingAnswerMarkedProvidedAndBrokenLineageStayBlocked() {
        Fixture f = new Fixture();
        QuestionInput ref = f.linkQuestion(List.of(fail("KNOWLEDGE_POINT"), fail("ORIGIN")), "DERIVED");
        f.question.setAnswerHtml(null);
        ref.answerAvailability = "PROVIDED";
        CheckResult checked = f.evaluate();
        assertEquals("BLOCKED", checked.status);
        var item = checked.items.get(0);
        assertNull(item.publicationOnly);
        assertEquals(List.of("ANSWER_NOT_INGESTED", "ORIGIN", "NOT_APPROVABLE"),
                item.issues.stream().map(PublicationModels.Issue::code).toList());
    }

    @Test void frozenMotherIdentitySurvivesWithoutAnyHistoricalSourceIds() {
        Fixture f = new Fixture();
        f.linkQuestion(List.of(fail("CHAPTER")), "DERIVED");
        when(f.bridge.lineageEvidence(7L)).thenReturn(new ReviewModels.PublicationLineageEvidence("binding-7", List.of(), List.of()));
        CheckResult checked = f.evaluate();
        assertEquals("PASSED", checked.status);
        var item = f.support.decode(f.support.encode(checked), CheckResult.class).items.get(0);
        assertEquals("binding-7", item.lineageEvidenceId);
        assertTrue(item.sourceEvidence.isEmpty());
    }

    private static ReviewModels.Check fail(String code) {
        return new ReviewModels.Check(code, code, false);
    }

    private static class Fixture {
        final PublicationMapper mapper = mock(PublicationMapper.class);
        final KbQuestionMapper questions = mock(KbQuestionMapper.class);
        final KbPublicationReviewBridge bridge = mock(KbPublicationReviewBridge.class);
        final KbReviewService reviews = mock(KbReviewService.class);
        final IKbAssetService assets = mock(IKbAssetService.class);
        final PublicationProperties properties = new PublicationProperties();
        final PublicationSupport support = new PublicationSupport(mock(PlatformTransactionManager.class), new KbReviewGate(), properties);
        final PublicationGraph graph = spy(new PublicationGraph(mapper, support, assets));
        final PublicationService service = new PublicationService(mapper, support, graph, mock(KbAgentSubmissionMapper.class));
        final PublicationCheckService checks = new PublicationCheckService(service, bridge, questions, reviews);
        final Publication row = new Publication();
        final Input input = new Input();
        final ProductInput product = new ProductInput();
        final FileInput remote = new FileInput();
        final KbAsset pdf = new KbAsset();
        final KbQuestion question = new KbQuestion();

        Fixture() {
            row.id = 8L; row.rowVersion = 0L; row.contentVersion = 1L;
            input.title = "练习"; input.postTitle = "练习说明"; input.postBody = "按实际 PDF 发布"; input.referenceSources = List.of();
            product.productId = 1L; product.sortOrder = 1; product.questionListStatus = "UNKNOWN";
            product.expectedQuestionCount = 105; product.evidenceAssetId = 2L; product.note = "已逐页核实题位及题单覆盖";
            product.questions = List.of(); input.products = List.of(product);
            ImageInput image = new ImageInput(); image.assetId = 3L; image.sortOrder = 1; input.images = List.of(image);
            ShareInput share = new ShareInput(); share.shareUrl = "https://pan.baidu.com/s/reviewed-pdf"; share.sortOrder = 1;
            remote.productId = 1L; remote.remoteFileName = "练习.pdf"; remote.remoteFileSize = 100L;
            remote.mappingStatus = "VERIFIED"; remote.verificationNote = "网盘文件已下载核对字节";
            share.files = List.of(remote); input.baiduShares = List.of(share);
            ProductFact fact = new ProductFact(); fact.id = 1L; fact.assetId = 2L;
            pdf.setContentType("application/pdf"); pdf.setFileSize(100L); pdf.setSha256(HASH);
            KbAsset cover = new KbAsset(); cover.setContentType("image/png");
            when(assets.requireReady(2L)).thenReturn(pdf);
            when(assets.requireReady(3L)).thenReturn(cover);
            when(mapper.productFacts(anyList())).thenReturn(List.of(fact));
            doReturn(input).when(graph).read(row);
        }

        QuestionInput linkQuestion(List<ReviewModels.Check> failureChecks, String creationKind) {
            product.questionListStatus = "VERIFIED"; product.expectedQuestionCount = 1;
            QuestionInput ref = new QuestionInput(); ref.seq = 1; ref.questionId = 7L;
            ref.observedQuestionVersion = 2L; ref.observedContentHash = HASH; ref.answerAvailability = "UNKNOWN";
            product.questions = List.of(ref);
            question.setCreationKind(creationKind); question.setAnswerHtml("<p>1</p>");
            when(questions.selectById(7L)).thenReturn(question);
            var readiness = new ReviewModels.Readiness("7", "2", "DRAFT", false, false,
                    "PRD012-QUALITY-1", failureChecks, null, null, HASH, null);
            when(bridge.inspect(any(), eq(7L))).thenReturn(readiness);
            return ref;
        }

        CheckResult evaluate() { return checks.evaluate(row, true); }
    }
}
