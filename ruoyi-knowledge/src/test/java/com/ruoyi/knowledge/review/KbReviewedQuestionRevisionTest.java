package com.ruoyi.knowledge.review;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.ruoyi.common.core.domain.entity.SysUser;
import com.ruoyi.common.core.domain.model.LoginUser;
import com.ruoyi.knowledge.composition.KbPaperOccurrenceCompletion;
import com.ruoyi.knowledge.domain.KbQuestion;
import com.ruoyi.knowledge.importing.ReviewedQuestionRevisionWriter;
import com.ruoyi.knowledge.mapper.KbAutomaticReviewMapper;
import com.ruoyi.knowledge.mapper.KbReviewMapper;
import com.ruoyi.knowledge.review.ReviewModels.Check;
import com.ruoyi.knowledge.review.ReviewModels.Snapshot;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

class KbReviewedQuestionRevisionTest {
    @TempDir Path directory;

    @Test
    void existingReadyQuestionSurvivesPreflightAndRejectedCandidateAndApprovedReceiptReopens() throws Exception {
        var beforeQuestion = question(9L);
        var afterQuestion = question(10L);
        beforeQuestion.setDifficulty(null);
        String oldHash = "a".repeat(64);
        String newHash = "b".repeat(64);
        String operationId = "same-version-revision";
        var patch = JsonNodeFactory.instance.objectNode().put("difficulty", "MEDIUM");
        var proof = new ReviewedQuestionRevision.Evidence("independent-agent-run",
                "1".repeat(64), "2".repeat(64), "3".repeat(64));
        var reviews = mock(KbReviewService.class);
        var proofs = mock(KbReviewProofs.class);
        var sources = mock(KbAutomaticReviewMapper.class);
        var dependencies = mock(KbReviewMapper.class);
        var writer = mock(ReviewedQuestionRevisionWriter.class);
        var occurrences = mock(KbPaperOccurrenceCompletion.class);
        var transactions = mock(PlatformTransactionManager.class);
        var outcomes = new java.util.ArrayList<Boolean>();
        when(transactions.getTransaction(any())).thenAnswer(invocation -> new SimpleTransactionStatus());
        doAnswer(invocation -> {
            org.springframework.transaction.TransactionStatus status = invocation.getArgument(0);
            outcomes.add(status.isRollbackOnly());
            return null;
        }).when(transactions).commit(any());
        when(proofs.basis(beforeQuestion)).thenReturn(oldHash);
        when(proofs.basis(afterQuestion)).thenReturn(newHash);
        var before = new Snapshot("41", "9", "READY", oldHash, List.of());
        var after = new Snapshot("41", "10", "READY", newHash, List.of());
        var previous = new ReviewModels.Prepared("legacy-approval", "a".repeat(64), "APPROVE", "reviewer",
                "Prior approved version", ReviewPolicies.STANDARD, new Snapshot("41", "8", "DRAFT", oldHash, List.of()),
                before, null);
        when(reviews.approval(41L)).thenReturn(previous);
        when(reviews.currentApproval(beforeQuestion, previous)).thenReturn(true);
        when(proofs.preservesCurrentChildren(41L, previous)).thenReturn(true);
        when(dependencies.impact(41L)).thenReturn(new ReviewModels.Impact(0, 0, 1));
        when(reviews.snapshot(beforeQuestion)).thenReturn(before);
        when(reviews.snapshot(afterQuestion)).thenReturn(after);
        when(reviews.current(41L, true)).thenReturn(beforeQuestion, afterQuestion);
        when(reviews.current(41L, false)).thenReturn(afterQuestion);
        when(reviews.revisionChecks(afterQuestion, false)).thenReturn(List.of(new Check("ANSWER", "核对答案", true)));
        when(sources.sourceEvidence(41L)).thenReturn(List.of(new KbAutomaticReviewMapper.SourceEvidence(false, true)));
        when(sources.hasLocatedOriginal(41L, true)).thenReturn(true);
        when(writer.revisionId(41L)).thenReturn(null);
        var candidate = new ReviewedQuestionRevisionWriter.Candidate(patch, List.of(4L), "MEDIUM", null, null);
        when(writer.candidate(beforeQuestion, patch)).thenReturn(candidate);
        when(writer.sharedHash(candidate)).thenReturn("c".repeat(64));
        when(writer.chaptersMatch(41L)).thenReturn(true);
        when(writer.saveShared(afterQuestion, candidate, "materials")).thenReturn(501L);
        when(proofs.evidence(afterQuestion, null)).thenReturn(List.of());
        Path reviewDirectory = Files.createDirectory(directory.resolve("knowledge-review"));
        login();
        try (var ledger = new KbReviewLedger(reviewDirectory.toString())) {
            var service = new KbReviewedQuestionRevisionService(new KbReviewGate(), ledger, reviews, proofs, sources,
                    dependencies, writer, occurrences, transactions);
            var preview = service.revise(command(operationId, oldHash, true, patch, null, null));
            assertEquals("READY_TO_APPROVE", preview.status(), preview::message);
            assertEquals("9", preview.rowVersion());
            assertNull(preview.contentRevisionId());
            assertEquals(List.of(true), outcomes);
            assertNull(ledger.prepared(operationId));
            verify(writer, never()).saveShared(any(), any(), anyString());

            when(reviews.current(41L, true)).thenReturn(beforeQuestion, afterQuestion);
            var stale = service.revise(command(operationId, oldHash, false, patch, "0".repeat(64), proof));
            assertEquals("CANDIDATE_MISMATCH", stale.reasonCode());
            assertEquals("9", stale.rowVersion());
            assertEquals(List.of(true, true), outcomes);
            assertNull(ledger.prepared(operationId));

            when(reviews.current(41L, true)).thenReturn(beforeQuestion, afterQuestion);
            var request = command(operationId, oldHash, false, patch, preview.candidateContentHash(), proof);
            var approval = service.revise(request);
            assertEquals("APPROVED", approval.status());
            assertEquals("10", approval.rowVersion());
            assertEquals("501", approval.contentRevisionId());
            assertEquals(List.of(true, true, false), outcomes);
            var journal = ledger.prepared(operationId);
            assertEquals("APPROVE", journal.action());
            assertEquals(proof, ledger.revisionEvidence(journal).evidence());
            assertEquals("legacy-approval", ReviewedQuestionRevision.compatiblePriorApprovalId(journal));
            assertEquals("CONFIRMED", ledger.terminal(operationId).outcome());
            try (var files = Files.list(reviewDirectory)) {
                assertTrue(files.noneMatch(path -> path.getFileName().toString().contains("revision-evidence")));
            }
            when(writer.revisionId(41L)).thenReturn(501L);
            when(reviews.currentApproval(afterQuestion, journal)).thenReturn(true);
            assertEquals("ALREADY_APPROVED", service.revise(request).status());
            verify(writer).saveShared(afterQuestion, candidate, "materials");

            when(reviews.current(41L, true)).thenReturn(beforeQuestion, afterQuestion);
            when(writer.revisionId(41L)).thenReturn(null);
            var changedSource = new Snapshot("41", "10", "READY", newHash,
                    List.of(new ReviewModels.Fact("SOURCE", "32", "new-source")));
            when(reviews.snapshot(afterQuestion)).thenReturn(changedSource);
            var incompatible = service.revise(command("source-revision", oldHash, true, patch, null, null));
            assertEquals("DEPENDENT_QUESTIONS", incompatible.reasonCode());
            assertEquals(List.of(true, true, false, true), outcomes);
            assertNull(ledger.prepared("source-revision"));

            when(reviews.current(41L, true)).thenReturn(beforeQuestion, afterQuestion);
            when(reviews.snapshot(afterQuestion)).thenReturn(after);
            when(proofs.preservesCurrentChildren(41L, previous)).thenReturn(false);
            var interruptedChain = service.revise(command("missing-frozen-anchor", oldHash, true, patch, null, null));
            assertEquals("DEPENDENT_QUESTIONS", interruptedChain.reasonCode());
            assertEquals(List.of(true, true, false, true, true), outcomes);
            assertNull(ledger.prepared("missing-frozen-anchor"));
        } finally {
            SecurityContextHolder.clearContext();
        }
        try (var reopened = new KbReviewLedger(reviewDirectory.toString())) {
            var approval = reopened.operations().get(0);
            assertEquals("APPROVE", approval.action());
            assertEquals(501L, reopened.revisionEvidence(approval).contentRevisionId());
            assertEquals("CONFIRMED", reopened.terminal(operationId).outcome());
        }
    }

    private static KbQuestion question(long rowVersion) {
        var question = new KbQuestion();
        question.setId(41L);
        question.setStatus("READY");
        question.setCreationKind("EXTRACTED");
        question.setDifficulty("MEDIUM");
        question.setV2RecordJson("{\"schemaVersion\":\"kb-question-records/v2\",\"metadata\":{}}");
        question.setRowVersion(rowVersion);
        return question;
    }

    private static ReviewedQuestionRevision.Command command(String key, String hash, boolean dryRun, ObjectNode patch,
            String candidateHash, ReviewedQuestionRevision.Evidence evidence) {
        return new ReviewedQuestionRevision.Command(key, 41L, 9L, null, hash, dryRun,
                java.util.Map.of("difficulty", patch.path("difficulty").asString()), candidateHash, evidence);
    }

    private static void login() {
        SysUser principal = new SysUser();
        principal.setUserId(132L);
        principal.setUserName("materials");
        var user = new LoginUser(132L, null, principal, Set.of("knowledge:question:edit", "knowledge:question:approve"));
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(user, null, List.of()));
    }
}
