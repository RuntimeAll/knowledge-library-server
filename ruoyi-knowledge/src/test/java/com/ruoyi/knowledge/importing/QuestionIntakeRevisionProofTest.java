package com.ruoyi.knowledge.importing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.html.KbHtmlCodec;
import com.ruoyi.knowledge.mapper.KbAutomaticReviewMapper;
import com.ruoyi.knowledge.mapper.KbAutomaticReviewMapper.SharedRevision;
import com.ruoyi.knowledge.mapper.KbAutomaticReviewMapper.UpdateReceipt;
import com.ruoyi.knowledge.storage.IKbAssetService;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.ObjectNode;

class QuestionIntakeRevisionProofTest {
    private static final LocalDate START = LocalDate.of(2026, 12, 14);
    private static final String ACTOR = "fixture-maker";
    private static final String KEY = "fixture-origin";
    private static final String ANCHOR = """
            {"questionId":"10","schemaVersion":"kb-question-records/v2","creationKind":"AUTHORED",
             "authorshipNote":"自编","stem":"1+1=?","stemHtml":"<p>1+1=?</p>","answerHtml":"<p>2</p>",
             "metadata":{"subject":"MATH","questionType":"FILL","contentKind":"EXERCISE","kpIds":["3"]},
             "sourceSnapshot":{"intakeEvidence":{"clientKey":"fixture-origin"}}}
            """;
    private final KbAutomaticReviewMapper mapper = mock(KbAutomaticReviewMapper.class);
    private final IKbAssetService assets = mock(IKbAssetService.class);
    private final QuestionV2Validator validator = new QuestionV2Validator();
    private final QuestionIntakeRevisionProof proof =
            new QuestionIntakeRevisionProof(mapper, assets, validator, new KbHtmlCodec());

    @Test void verifiesBothCommittedUpdatesAfterApprovedDependencyDemotion() {
        var first = submitted(31, 2, "<p>1+1=2</p>");
        var second = submitted(32, 3, "<p>相加得2</p>");
        String firstResult = replay(first, ANCHOR);
        setRevisions(1, 4, new SharedRevision(100, 0, ANCHOR, ACTOR),
                new SharedRevision(103, 3, firstResult, ACTOR),
                new SharedRevision(104, 4, replay(second, firstResult), ACTOR));
        setReceipts(second.receipt(), first.receipt());

        assertEquals(List.of(31L, 32L), verify(1, true, 4, 104));
    }

    @Test void verifiesCurrentContentAfterFirstUpdateAndIgnoresEvidenceOnlyReceiptAtSameVersion() {
        var first = submitted(31, 0, "<p>1+1=2</p>");
        var evidenceOnly = submitted(32, 1, "<p>1+1=2</p>");
        setRevisions(0, 1, new SharedRevision(100, 0, ANCHOR, ACTOR),
                new SharedRevision(101, 1, replay(first, ANCHOR), ACTOR));
        setReceipts(evidenceOnly.receipt(), first.receipt());

        assertEquals(List.of(31L), verify(0, false, 1, 101));
    }

    @Test void derivesRevisionProofUsingTheActualUpdateKeyInsteadOfTheOriginalDerivationKey() {
        var derived = (ObjectNode) QuestionV2Validator.JSON.readTree(ANCHOR);
        derived.put("creationKind", "DERIVED");
        derived.remove("authorshipNote");
        derived.putObject("derivation").put("variantType", "SAME_STRUCTURE");
        var updated = submittedPatch(31, 0, "fixture-variant-revision", "\"analysisHtml\":\"<p>两数相加</p>\"");
        String prior = derived.toString();
        setRevisions(0, 1, new SharedRevision(100, 0, prior, ACTOR),
                new SharedRevision(101, 1, replay(updated, prior), ACTOR));
        setReceipts(List.of("fixture-variant-revision"), updated.receipt());

        assertEquals(List.of(31L), verify(0, false, 1, 101));
    }

    @Test void matchingInputVersionDoesNotAuthorizeAnUnrelatedResult() {
        var official = submitted(31, 2, "<p>1+1=2</p>");
        var unrelated = submitted(32, 2, "<p>同一行版本的另一结果</p>");
        setRevisions(1, 3, new SharedRevision(100, 0, ANCHOR, ACTOR),
                new SharedRevision(103, 3, replay(unrelated, ANCHOR), ACTOR));
        setReceipts(official.receipt());

        assertEquals(List.of(), verify(1, true, 3, 103));
    }

    @Test void canonicalizedArchiveFieldOrderCanOnlyChangeTheGeneratedSourceFingerprint() {
        String items = """
                "metadata":{"unitKind":"GROUP"},"items":[%s,
                {"key":"b","stem":"2+2=?","stemHtml":"<p>2+2=?</p>","questionType":"FILL"}]
                """;
        var archived = submittedPatch(31, 2, items.formatted("""
                {"key":"a","questionType":"FILL","stem":"1+1=?","stemHtml":"<p>1+1=?</p>"}
                """));
        var originalOrder = submittedPatch(32, 2, items.formatted("""
                {"stem":"1+1=?","stemHtml":"<p>1+1=?</p>","questionType":"FILL","key":"a"}
                """));
        String stored = replay(originalOrder, ANCHOR);
        assertNotEquals(QuestionV2Validator.JSON.readTree(stored).path("sourceFingerprint"),
                QuestionV2Validator.JSON.readTree(replay(archived, ANCHOR)).path("sourceFingerprint"));
        setRevisions(1, 3, new SharedRevision(100, 0, ANCHOR, ACTOR),
                new SharedRevision(103, 3, stored, ACTOR));
        setReceipts(archived.receipt());

        assertEquals(List.of(31L), verify(1, true, 3, 103));
    }

    @Test void sourceFingerprintAloneCannotProveAContentRevision() {
        var initial = submitted(31, 0, "<p>1+1=2</p>");
        String prior = replay(initial, ANCHOR);
        var noOp = submitted(32, 2, "<p>1+1=2</p>");
        var changedDigest = (ObjectNode) QuestionV2Validator.JSON.readTree(prior);
        changedDigest.put("sourceFingerprint", "a".repeat(64));
        setRevisions(1, 3, new SharedRevision(100, 0, prior, ACTOR),
                new SharedRevision(103, 3, changedDigest.toString(), ACTOR));
        setReceipts(noOp.receipt());

        assertEquals(List.of(), verify(1, true, 3, 103));
    }

    @Test void differentRevisionAuthorBlocksBeforeReadingEvidence() {
        var updated = submitted(31, 2, "<p>1+1=2</p>");
        setRevisions(1, 3, new SharedRevision(100, 0, ANCHOR, ACTOR),
                new SharedRevision(103, 3, replay(updated, ANCHOR), "another-user"));
        setReceipts(updated.receipt());

        assertEquals(List.of(), verify(1, true, 3, 103));
        verifyNoInteractions(assets);
    }

    @Test void distinguishesAlteringStoredEvidenceFromTemporaryReadFailure() {
        var updated = submitted(31, 2, "<p>1+1=2</p>");
        setRevisions(1, 3, new SharedRevision(100, 0, ANCHOR, ACTOR),
                new SharedRevision(103, 3, replay(updated, ANCHOR), ACTOR));
        setReceipts(updated.receipt());
        when(assets.openContent(updated.receipt().assetId())).thenReturn(new ByteArrayInputStream(new byte[1]));
        assertEquals(List.of(), verify(1, true, 3, 103));

        when(assets.openContent(updated.receipt().assetId())).thenReturn(new InputStream() {
            @Override public int read() throws IOException { throw new IOException("local fixture read failure"); }
        });
        assertEquals(503, assertThrows(ServiceException.class, () -> verify(1, true, 3, 103)).getCode());
    }

    private void setRevisions(long anchor, long current, SharedRevision... revisions) {
        when(mapper.sharedRevisionChain(eq(10L), eq(anchor), eq(current), anyInt())).thenReturn(List.of(revisions));
    }

    private void setReceipts(UpdateReceipt... receipts) {
        setReceipts(List.of(KEY), receipts);
    }

    private void setReceipts(List<String> keys, UpdateReceipt... receipts) {
        when(mapper.committedUpdates(eq(10L), eq(ACTOR), eq(keys), eq(START), anyInt()))
                .thenReturn(List.of(receipts));
    }

    private List<Long> verify(long anchor, boolean approved, long current, long revision) {
        return proof.verifiedUpdateItems(10, ACTOR, START, anchor, approved, current, revision);
    }

    private Submitted submitted(long itemId, long version, String analysisHtml) {
        return submittedPatch(itemId, version, "\"analysisHtml\":\"" + analysisHtml + "\"");
    }

    private Submitted submittedPatch(long itemId, long version, String fields) {
        return submittedPatch(itemId, version, KEY, fields);
    }

    private Submitted submittedPatch(long itemId, long version, String key, String fields) {
        var envelope = QuestionV2Validator.JSON.readTree("""
                {
                  "schemaVersion":"question-intake/v2",
                  "request":{"schemaVersion":"kb-question-records/v2","idempotencyKey":"fixture-%d","origin":"local",
                    "records":[{"intent":"update","clientKey":"%s","questionId":"10","rowVersion":"%d",%s}]},
                  "intake":[{"clientKey":"%s"}]
                }
                """.formatted(itemId, key, version, fields, key));
        byte[] bytes = QuestionV2Validator.JSON.writeValueAsBytes(envelope);
        String digest = QuestionIntakeService.fingerprint(bytes);
        String fingerprint = QuestionIntakeService.fingerprint(QuestionV2Validator.JSON.writeValueAsBytes(
                Arrays.asList("question-intake/v2", null, digest)));
        long assetId = itemId + 100;
        when(assets.openContent(assetId)).thenAnswer(invocation -> new ByteArrayInputStream(bytes));
        return new Submitted(new UpdateReceipt(itemId + 200, itemId, 0, key, "fixture-" + itemId, assetId,
                bytes.length, digest, fingerprint, null), validator.validate(envelope));
    }

    private String replay(Submitted update, String prior) {
        var input = update.input();
        return new QuestionV2IntakeContent(assets, new KbHtmlCodec()).replayUpdate(prior,
                input.request().path("records").path(0), input.evidence().get(update.receipt().clientKey()),
                input.resources(), null, 10).toString();
    }

    private record Submitted(UpdateReceipt receipt, QuestionV2Validator.Input input) {}
}
