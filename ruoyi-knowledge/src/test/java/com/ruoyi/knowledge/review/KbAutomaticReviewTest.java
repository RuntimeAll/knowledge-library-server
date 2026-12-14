package com.ruoyi.knowledge.review;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.alibaba.fastjson2.JSON;
import com.ruoyi.common.core.domain.entity.SysUser;
import com.ruoyi.common.core.domain.model.LoginUser;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.domain.KbQuestion;
import com.ruoyi.knowledge.html.KbHtmlCodec;
import com.ruoyi.knowledge.importing.KbRecordHtmlConverter;
import com.ruoyi.knowledge.mapper.KbQuestionMapper;
import com.ruoyi.knowledge.mapper.KbReviewMapper;
import com.ruoyi.knowledge.service.impl.KnowledgeDictionary;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.SimpleTransactionStatus;

/** Exercises the real service, file ledger and use projections with isolated persistence doubles. */
class KbAutomaticReviewTest {
    private static final long QUESTION_ID = 7L;
    private static final long REVISION_ID = 201L;
    private static final String CLIENT_KEY = "grade-3:day-13:q04";
    private static final String BATCH_KEY = "grade-3:day-13:v1";
    private static final String BATCH_HASH = "a".repeat(64);
    private static final String SUBMISSION_HASH = "b".repeat(64);
    private static final String SOLUTION_HASH = "c".repeat(64);
    private static final String APPROVE_PERMISSION = "knowledge:question:approve";
    private static final String SYSTEM_ACTOR = "__system_question_auto_review__";

    @TempDir Path directory;
    private KbReviewLedger ledger;
    private KbReviewGate gate;
    private KbQuestionMapper questions;
    private KbReviewMapper mapper;
    private KbReviewProofs proofs;
    private KbAutomaticReviewQualification qualification;
    private KbReviewService reviews;
    private KbQuestion question;
    private PlatformTransactionManager transactions;

    @BeforeEach void setup() {
        ledger = new KbReviewLedger(directory.toString());
        gate = new KbReviewGate();
        questions = mock(KbQuestionMapper.class);
        mapper = mock(KbReviewMapper.class);
        qualification = mock(KbAutomaticReviewQualification.class);
        proofs = new KbReviewProofs(ledger, gate, mapper, questions, mock(KbCandidateProxy.class),
                new KbRecordHtmlConverter(), new KbHtmlCodec());
        transactions = mock(PlatformTransactionManager.class);
        when(transactions.getTransaction(any())).thenAnswer(invocation -> new SimpleTransactionStatus());
        reviews = new KbReviewService(ledger, gate, questions, mapper, mock(KnowledgeDictionary.class),
                proofs, transactions, true);
        reviews.setAutomaticReviewQualification(qualification);

        question = new KbQuestion();
        question.setId(QUESTION_ID);
        question.setRowVersion(0L);
        question.setStatus("DRAFT");
        question.setSubject("MATH");
        question.setQuestionType("FILL");
        question.setContentKind("EXERCISE");
        question.setCreationKind("AUTHORED");
        question.setCreateBy("yumi-materials");
        question.setContentRevisionId(REVISION_ID);
        question.setStemHtml("<p>2 + 3 = ____</p>");
        question.setAnswerHtml("<p>5</p>");
        question.setV2RecordJson("{\"authorshipNote\":\"原创算式\"}");
        question.setKpIds(List.of(3L));
        question.setAssetIds(List.of());
        when(questions.selectById(QUESTION_ID)).thenReturn(question);
        when(questions.lockById(QUESTION_ID)).thenReturn(question);
        when(questions.selectKpIds(QUESTION_ID)).thenReturn(List.of(3L));
        when(questions.selectAssetIds(QUESTION_ID)).thenReturn(List.of());
        when(mapper.facts(QUESTION_ID))
                .thenReturn(List.of(new ReviewModels.Fact("CONTENT", "7", "current-content")));
        when(qualification.currentContentRevisionId(QUESTION_ID)).thenReturn(REVISION_ID);
        when(qualification.currentRevisionExistedAt(QUESTION_ID, REVISION_ID, 1L)).thenReturn(true);
        when(qualification.checks(eq(question), eq("yumi-materials"), eq(CLIENT_KEY))).thenReturn(List.of(
                new ReviewModels.Check("INTAKE", "已核对录题身份", true)));
        stubQuestionStateChanges(question);
        login(132L, Set.of(APPROVE_PERMISSION));
    }

    @AfterEach void cleanUp() throws Exception {
        SecurityContextHolder.clearContext();
        ledger.close();
    }

    @Test void preflightDoesNotWriteOrTurnDraftReady() {
        var item = singleResult(batch(true, currentItem()));
        assertEquals("READY_TO_APPROVE", item.status(), item.toString());
        assertEquals("0", item.rowVersion());
        assertEquals("201", item.contentRevisionId());
        assertTrue(item.checks().stream().allMatch(ReviewModels.Check::passed));
        assertEquals("DRAFT", question.getStatus());
        assertTrue(ledger.operations().isEmpty());
        verify(mapper, never()).changeState(anyLong(), anyLong(), anyString(), anyString());
    }

    @Test void changingTheConfiguredAccountDoesNotInvalidateHistoricalSystemEvidence() {
        var command = batch(false, currentItem());
        var accepted = singleResult(command);
        assertEquals("APPROVED", accepted.status());
        reviews.setAutomaticReviewUserId(233L);

        assertEquals(403, assertThrows(ServiceException.class, () -> reviews.autoApproveBatch(command)).getCode());
        assertTrue(reviews.readiness(QUESTION_ID).eligible());
        assertTrue(ledger.prepared(accepted.operationId()).evidence().stream()
                .anyMatch(e -> "AUTO_REQUESTOR".equals(e.kind()) && "132:yumi-materials".equals(e.identity())));
    }

    @Test void systemReviewBecomesUsableAndFreezableAndOriginalRequestReplays() {
        var command = batch(false, currentItem());
        assertEquals(400, assertThrows(ServiceException.class, () -> reviews.act(QUESTION_ID, "APPROVE",
                new ReviewModels.Command("human-attempt", 0L, "需要查看当前题元", false, null,
                        proofs.basis(question)))).getCode());
        var item = singleResult(command);
        assertEquals("APPROVED", item.status(), item.toString());
        assertEquals("0", item.previousRowVersion());
        assertEquals("1", item.rowVersion());
        assertEquals("201", item.contentRevisionId());
        assertEquals(proofs.basis(question), item.contentHash());
        assertNotNull(item.operationId());
        var prepared = ledger.prepared(item.operationId());
        assertEquals("AUTO_APPROVE", prepared.action());
        assertEquals(SYSTEM_ACTOR, prepared.actor());
        assertEquals("PRD109-AUTO-QUALITY-1", prepared.policyVersion());
        assertEquals("CONFIRMED", ledger.terminal(item.operationId()).outcome());
        assertTrue(prepared.evidence().contains(new ReviewModels.Evidence("AUTO_BATCH", BATCH_KEY, BATCH_HASH)));
        assertTrue(prepared.evidence().contains(new ReviewModels.Evidence("AUTO_SUBMISSION", CLIENT_KEY, SUBMISSION_HASH)));
        assertTrue(prepared.evidence().contains(new ReviewModels.Evidence("AUTO_SOLUTION", "201", SOLUTION_HASH)));
        var originalBytes = JSON.toJSONBytes(prepared);

        assertTrue(reviews.readiness(QUESTION_ID).eligible());
        assertTrue(reviews.publicationReadiness(QUESTION_ID).eligible());
        assertTrue(reviews.unavailableIds(List.of(QUESTION_ID)).isEmpty());
        gate.enter();
        try {
            var approval = reviews.freezeApprovals(List.of(QUESTION_ID)).get(QUESTION_ID);
            assertEquals(item.operationId(), approval.operationId());
            var frozen = reviews.freezeParent(QUESTION_ID, 1L, null, item.contentHash());
            assertEquals(item.operationId(), frozen.approvalOperationId());
        } finally {
            gate.leave();
        }

        var repeated = singleResult(command);
        assertEquals("ALREADY_APPROVED", repeated.status());
        assertEquals(item.operationId(), repeated.operationId());
        assertEquals(item.rowVersion(), repeated.rowVersion());
        assertArrayEquals(originalBytes, JSON.toJSONBytes(ledger.prepared(item.operationId())));
        verify(mapper).changeState(QUESTION_ID, 0L, "READY", SYSTEM_ACTOR);
    }

    @Test void derivedQuestionCanUseAnAutomaticallyReviewedMotherAndBecomeUsable() {
        var parent = singleResult(batch(false, currentItem()));
        assertEquals("APPROVED", parent.status(), parent.toString());
        var child = new KbQuestion();
        child.setId(8L);
        child.setStatus("DRAFT");
        child.setRowVersion(0L);
        child.setSubject("MATH");
        child.setQuestionType("FILL");
        child.setContentKind("EXERCISE");
        child.setCreationKind("DERIVED");
        child.setCreateBy("yumi-materials");
        child.setStemHtml("<p>4 + 5 = ____</p>");
        child.setAnswerHtml("<p>9</p>");
        child.setContentRevisionId(202L);
        child.setKpIds(List.of(3L));
        child.setAssetIds(List.of());
        when(questions.selectById(8L)).thenReturn(child);
        when(questions.lockById(8L)).thenReturn(child);
        when(questions.selectKpIds(8L)).thenReturn(List.of(3L));
        when(questions.selectAssetIds(8L)).thenReturn(List.of());
        when(mapper.facts(8L)).thenReturn(List.of(new ReviewModels.Fact("PARENT", "7", "frozen")));
        when(mapper.importIdentityMatches(any())).thenReturn(1);
        when(mapper.frozenParentMatches(8L, QUESTION_ID)).thenReturn(1);
        when(qualification.currentContentRevisionId(8L)).thenReturn(202L);
        stubQuestionStateChanges(child);

        gate.enter();
        try {
            child.setReviewParentFreeze(reviews.freezeParent(QUESTION_ID, 1L, null, parent.contentHash()));
            var submission = new KbQuestion();
            submission.setImportClientKey("variant-key");
            proofs.bindImport(child, submission, "yumi-materials", "d".repeat(64));
        } finally {
            gate.leave();
        }
        var item = new ReviewModels.AutoBatchItem(8L, "variant-key", 0L, 202L,
                proofs.basis(child), SUBMISSION_HASH, SOLUTION_HASH);
        var result = singleResult(batch(false, item));

        assertEquals("APPROVED", result.status(), result.toString());
        assertTrue(reviews.readiness(8L).eligible());
        assertTrue(ledger.prepared(result.operationId()).evidence().stream().anyMatch(e -> "BINDING".equals(e.kind())));
    }

    @Test void existingEligibleVersionIsReusedWithoutSecondApproval() {
        var prior = approveManually();
        var result = singleResult(batch(false, currentItem()));
        assertEquals("ALREADY_READY", result.status());
        assertEquals(prior.operationId(), result.operationId());
        assertEquals("1", result.rowVersion());
        assertEquals(1, ledger.operations().size());
        verify(mapper, times(1)).changeState(eq(QUESTION_ID), anyLong(), eq("READY"), anyString());
    }

    @Test void dependencyDemotionWithAnIdenticalApprovalBasisCanBeReviewedAtItsCurrentVersion() {
        var previous = approveManually();
        question.setStatus("DRAFT");
        question.setRowVersion(2L);
        var current = currentItem();
        var probe = singleResult(new ReviewModels.AutoBatchCommand(true, BATCH_KEY + ":recheck", BATCH_HASH,
                List.of(current)));
        assertEquals("READY_TO_APPROVE", probe.status(), probe.toString());
        assertFalse(reviews.readiness(QUESTION_ID).eligible());

        var outcome = singleResult(new ReviewModels.AutoBatchCommand(false, BATCH_KEY + ":recheck", BATCH_HASH,
                List.of(current)));
        assertEquals("APPROVED", outcome.status(), outcome.toString());
        assertEquals("2", outcome.previousRowVersion());
        assertEquals("3", outcome.rowVersion());
        assertEquals("CONFIRMED", ledger.terminal(previous.operationId()).outcome());
        assertTrue(reviews.readiness(QUESTION_ID).eligible());
    }

    @Test void refreshedEvidenceCannotReviveADemotedQuestionWithChangedApprovedDependencies() {
        approveManually();
        question.setStatus("DRAFT");
        question.setRowVersion(2L);
        when(mapper.facts(QUESTION_ID))
                .thenReturn(List.of(new ReviewModels.Fact("CONTENT", "7", "current-content"),
                        new ReviewModels.Fact("OUTLINE", "24", "changed")));
        var current = currentItem();

        var outcome = singleResult(new ReviewModels.AutoBatchCommand(false, BATCH_KEY + ":recheck", BATCH_HASH,
                List.of(current)));
        assertEquals("BLOCKED", outcome.status(), outcome.toString());
        assertEquals("LIFECYCLE_BLOCKED", outcome.reasonCode());
        assertFalse(reviews.readiness(QUESTION_ID).eligible());
        assertEquals(1, ledger.operations().size());
        verify(mapper, never()).changeState(QUESTION_ID, 2L, "READY", SYSTEM_ACTOR);
    }

    @Test void changedSharedMetadataCannotBeTreatedAsASystemDemotion() {
        approveManually();
        question.setStatus("DRAFT");
        question.setRowVersion(2L);
        question.setContentRevisionId(202L);
        when(qualification.currentContentRevisionId(QUESTION_ID)).thenReturn(202L);
        when(qualification.currentRevisionExistedAt(QUESTION_ID, 202L, 1L)).thenReturn(false);
        var outcome = singleResult(new ReviewModels.AutoBatchCommand(false, BATCH_KEY + ":recheck", BATCH_HASH,
                List.of(currentItem())));
        assertEquals("LIFECYCLE_BLOCKED", outcome.reasonCode());
        assertFalse(reviews.readiness(QUESTION_ID).eligible());
        verify(mapper, never()).changeState(QUESTION_ID, 2L, "READY", SYSTEM_ACTOR);
    }

    @Test void aVerifiedOwnUpdateCanBeRecheckedAndPublishedWithNewEvidence() {
        approveManually();
        advanceToRevisedDraft();
        var revision = currentItem();
        when(qualification.verifiedUpdateItems(revision, "yumi-materials", 1L, true)).thenReturn(List.of(991L));

        var result = singleResult(new ReviewModels.AutoBatchCommand(false, BATCH_KEY + ":update", BATCH_HASH,
                List.of(revision)));
        assertEquals("APPROVED", result.status(), result.toString());
        assertEquals("4", result.rowVersion());
        assertTrue(ledger.prepared(result.operationId()).reason().contains("991"));
        assertTrue(reviews.readiness(QUESTION_ID).eligible());
    }

    @Test void sameVersionEvidenceFromAnEarlierSystemReviewIsRejectedAfterUpdate() {
        assertEquals("APPROVED", singleResult(batch(false, currentItem())).status());
        advanceToRevisedDraft();
        var revision = currentItem();
        when(qualification.verifiedUpdateItems(revision, "yumi-materials", 1L, true)).thenReturn(List.of(991L));

        var result = singleResult(new ReviewModels.AutoBatchCommand(false, BATCH_KEY + ":update", BATCH_HASH,
                List.of(revision)));
        assertEquals("STALE_EVIDENCE", result.reasonCode(), result.toString());
        assertEquals("DRAFT", question.getStatus());
    }

    private void advanceToRevisedDraft() {
        question.setStatus("DRAFT");
        question.setRowVersion(3L);
        question.setContentRevisionId(202L);
        question.setAnalysisHtml("<p>把两个加数相加。</p>");
        when(qualification.currentContentRevisionId(QUESTION_ID)).thenReturn(202L);
    }

    @Test void withdrawnApprovalIsNotRevivedByReplayOrNewEvidence() {
        var command = batch(false, currentItem());
        assertEquals("APPROVED", singleResult(command).status());
        reviews.act(QUESTION_ID, "RETURN_TO_DRAFT",
                new ReviewModels.Command("withdraw", 1L, "使用人要求撤回", null, "STOP_USE"));

        assertEquals("APPROVAL_NO_LONGER_CURRENT", singleResult(command).reasonCode());
        var fresh = new ReviewModels.AutoBatchCommand(false, BATCH_KEY + ":fresh", BATCH_HASH, List.of(currentItem()));
        assertEquals("LIFECYCLE_BLOCKED", singleResult(fresh).reasonCode());
        assertFalse(reviews.readiness(QUESTION_ID).eligible());
        assertEquals("DRAFT", question.getStatus());
        assertEquals(2L, question.getRowVersion());
        verify(mapper, times(1)).changeState(eq(QUESTION_ID), anyLong(), eq("READY"), anyString());
    }

    @Test void rolledBackStateChangeCannotProduceReadyEvidence() {
        doReturn(0).when(mapper).changeState(QUESTION_ID, 0L, "READY", SYSTEM_ACTOR);
        var command = batch(false, currentItem());
        assertEquals("RETRY", singleResult(command).status());
        assertEquals("DRAFT", question.getStatus());
        var prepared = ledger.operations().get(0);
        var replayed = singleResult(command);
        assertEquals("BLOCKED", replayed.status());
        assertEquals("OPERATION_ABORTED", replayed.reasonCode());
        assertEquals("ABORTED", ledger.terminal(prepared.operationId()).outcome());
        assertFalse(reviews.readiness(QUESTION_ID).eligible());
        verify(mapper, times(1)).changeState(QUESTION_ID, 0L, "READY", SYSTEM_ACTOR);
    }

    @Test void responseLostAfterCommitIsReconciledFromTheSameOperationWithoutAnotherWrite() {
        doThrow(new TransactionSystemException("connection lost after commit")).doNothing().when(transactions).commit(any());
        var command = batch(false, currentItem());
        var first = singleResult(command);
        assertEquals("RETRY", first.status(), first.toString());
        assertEquals("READY", question.getStatus());
        var replayed = singleResult(command);
        assertEquals("ALREADY_APPROVED", replayed.status(), replayed.toString());
        assertEquals(first.operationId(), replayed.operationId());
        assertEquals("CONFIRMED", ledger.terminal(first.operationId()).outcome());
        verify(mapper).changeState(QUESTION_ID, 0L, "READY", SYSTEM_ACTOR);
    }

    @Test void changedSharedRevisionOrDependencyDigestCannotBeApproved() {
        var item = currentItem();
        when(qualification.currentContentRevisionId(QUESTION_ID)).thenReturn(202L);
        assertEquals("BLOCKED", singleResult(batch(false, item)).status());
        when(qualification.currentContentRevisionId(QUESTION_ID)).thenReturn(REVISION_ID);
        when(mapper.facts(QUESTION_ID)).thenReturn(List.of(new ReviewModels.Fact("KP", "3", "updated")));
        assertEquals("BLOCKED", singleResult(batch(false, item)).status());
        question.setRowVersion(1L);
        assertEquals("BLOCKED", singleResult(batch(false, item)).status());

        assertTrue(ledger.operations().isEmpty());
        verify(mapper, never()).changeState(anyLong(), anyLong(), anyString(), anyString());
    }

    @Test void missingAnswerAndRejectedSourceAreExposedWithoutTransition() {
        question.setAnswerHtml("");
        when(qualification.checks(eq(question), eq("yumi-materials"), eq(CLIENT_KEY))).thenReturn(List.of(
                new ReviewModels.Check("SOURCE_REJECTED", "出处被明确拒绝", false)));
        var command = batch(false, currentItem());
        var item = singleResult(command);

        assertEquals("BLOCKED", item.status());
        assertTrue(item.checks().stream().anyMatch(check -> !check.passed() && "ANSWER".equals(check.code())));
        assertTrue(item.checks().stream().anyMatch(check -> !check.passed() && "SOURCE_REJECTED".equals(check.code())));
        assertTrue(ledger.operations().isEmpty());
        verify(mapper, never()).changeState(anyLong(), anyLong(), anyString(), anyString());
    }

    @Test void otherAccountsAndMissingPermissionAreRejectedByTheService() {
        var command = batch(false, currentItem());
        login(130L, Set.of("*:*:*"));
        assertEquals(403, assertThrows(ServiceException.class, () -> reviews.autoApproveBatch(command)).getCode());
        login(132L, Set.of("knowledge:question:query"));
        assertEquals(403, assertThrows(ServiceException.class, () -> reviews.autoApproveBatch(command)).getCode());
        assertTrue(ledger.operations().isEmpty());
        verify(mapper, never()).changeState(anyLong(), anyLong(), anyString(), anyString());
    }

    @Test void duplicateQuestionIdsAreRejectedBeforeAnyTransition() {
        var item = currentItem();
        var command = new ReviewModels.AutoBatchCommand(false, BATCH_KEY, BATCH_HASH, List.of(item, item));
        assertEquals(400, assertThrows(ServiceException.class, () -> reviews.autoApproveBatch(command)).getCode());
        assertTrue(ledger.operations().isEmpty());
        verify(mapper, never()).changeState(anyLong(), anyLong(), anyString(), anyString());
    }

    private ReviewModels.AutoItemResult singleResult(ReviewModels.AutoBatchCommand command) {
        return reviews.autoApproveBatch(command).items().get(0);
    }

    private ReviewModels.Receipt approveManually() {
        return reviews.act(QUESTION_ID, "APPROVE", new ReviewModels.Command(
                "original", 0L, "已核对现有完整题目", true, null, proofs.basis(question)));
    }

    private ReviewModels.AutoBatchItem currentItem() {
        return new ReviewModels.AutoBatchItem(QUESTION_ID, CLIENT_KEY, question.getRowVersion(), question.getContentRevisionId(),
                proofs.basis(question), SUBMISSION_HASH, SOLUTION_HASH);
    }

    private static ReviewModels.AutoBatchCommand batch(boolean dryRun, ReviewModels.AutoBatchItem item) {
        return new ReviewModels.AutoBatchCommand(dryRun, BATCH_KEY, BATCH_HASH, List.of(item));
    }

    private void stubQuestionStateChanges(KbQuestion saved) {
        long id = saved.getId();
        when(mapper.changeState(eq(id), anyLong(), anyString(), anyString())).thenAnswer(invocation -> {
            Long version = invocation.getArgument(1);
            if (!Objects.equals(version, saved.getRowVersion())) {
                return 0;
            }
            saved.setRowVersion(version + 1);
            saved.setStatus(invocation.getArgument(2));
            return 1;
        });
        when(mapper.usableIds(eq(List.of(id)), anyString())).thenAnswer(invocation -> {
            List<ReviewModels.Approval> approvals = JSON.parseArray(invocation.getArgument(1),
                    ReviewModels.Approval.class);
            return "READY".equals(saved.getStatus()) && approvals.stream().anyMatch(approval ->
                    approval.questionId().equals(String.valueOf(id))
                            && approval.rowVersion().equals(saved.getRowVersion().toString())
                            && approval.contentHash().equals(KbQuestionFingerprint.content(saved)))
                    ? List.of(id) : List.of();
        });
    }

    private static void login(long userId, Set<String> permissions) {
        var user = new SysUser();
        user.setUserId(userId);
        user.setUserName("yumi-materials");
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new LoginUser(userId, null, user, permissions), null, List.of()));
    }
}
