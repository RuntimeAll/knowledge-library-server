package com.ruoyi.knowledge.review;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.LongStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Real immutable ledger with isolated mapper/transaction doubles; no database connection. */
class KbPublicationReviewBridgeTest {
    @TempDir Path directory;
    KbReviewLedger ledger;
    KbReviewGate gate;
    KbQuestionMapper questions;
    KbReviewMapper mapper;
    KbReviewProofs proofs;
    KbReviewService reviews;
    KbPublicationReviewBridge bridge;
    PublicationReviewContextValidator validator;
    KbQuestion question;
    final ReviewModels.PublicationContext context = new ReviewModels.PublicationContext(8L, 2L);

    @BeforeEach void setup() {
        ledger = spy(new KbReviewLedger(directory.toString()));
        gate = new KbReviewGate();
        questions = mock(KbQuestionMapper.class);
        mapper = mock(KbReviewMapper.class);
        validator = mock(PublicationReviewContextValidator.class);
        var beans = new StaticListableBeanFactory();
        beans.addBean("publicationValidator", validator);
        var provider = beans.getBeanProvider(PublicationReviewContextValidator.class);
        proofs = new KbReviewProofs(ledger, gate, mapper, questions, mock(KbCandidateProxy.class),
                new KbRecordHtmlConverter(), new KbHtmlCodec());
        proofs.setPublicationValidators(provider);
        var transactions = mock(PlatformTransactionManager.class);
        when(transactions.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());
        reviews = new KbReviewService(ledger, gate, questions, mapper, mock(KnowledgeDictionary.class), proofs, transactions, true);
        bridge = new KbPublicationReviewBridge(reviews, ledger, gate, proofs, provider);
        question = new KbQuestion();
        question.setId(7L); question.setRowVersion(0L); question.setStatus("DRAFT");
        question.setSubject("MATH"); question.setContentKind("EXERCISE"); question.setQuestionType("CHOICE");
        question.setCreationKind("AUTHORED"); question.setStemHtml("<p>2+3是多少？</p>");
        question.setKpIds(List.of(3L)); question.setAssetIds(List.of());
        when(questions.selectById(7L)).thenReturn(question);
        when(questions.lockById(7L)).thenReturn(question);
        when(questions.selectKpIds(7L)).thenReturn(List.of(3L));
        when(questions.selectAssetIds(7L)).thenReturn(List.of());
        when(mapper.facts(7L)).thenReturn(List.of(new ReviewModels.Fact("SOURCE", "10", "real-source")));
        when(mapper.changeState(eq(7L), anyLong(), anyString(), anyString())).thenAnswer(call -> {
            Long version = call.getArgument(1);
            if (!Objects.equals(version, question.getRowVersion())) { return 0; }
            question.setRowVersion(version + 1); question.setStatus(call.getArgument(2)); return 1;
        });
        when(mapper.usableIds(anyList(), anyString())).thenAnswer(call -> {
            List<ReviewModels.Approval> approvals = JSON.parseArray(call.getArgument(1), ReviewModels.Approval.class);
            return "READY".equals(question.getStatus()) && approvals.stream().anyMatch(a ->
                    a.questionId().equals("7") && a.rowVersion().equals(question.getRowVersion().toString())
                    && a.contentHash().equals(KbQuestionFingerprint.content(question))) ? List.of(7L) : List.of();
        });
        login("teacher", Set.of("knowledge:publication:sale", "knowledge:publication:check", "knowledge:question:approve", "knowledge:question:granularityException"));
    }

    @AfterEach void close() throws Exception {
        TransactionSynchronizationManager.setActualTransactionActive(false);
        SecurityContextHolder.clearContext(); ledger.close();
    }

    @Test void optionalAnswerApprovalIsUsableWithoutWeakeningOrdinaryApproval() {
        assertFalse(reviews.readiness(7L).canApprove());
        assertEquals(409, assertThrows(ServiceException.class,
                () -> reviews.act(7L, "APPROVE", command("ordinary", 0L))).getCode());
        assertTrue(bridge.inspect(context, 7L).canApprove());
        var result = bridge.approveOrReuse(context, "sale", 7L, command("child", 0L));
        assertEquals("APPROVED", result.mode());
        assertEquals("PRD012-QUALITY-1", result.evidence().policyVersion());
        assertEquals("1", result.evidence().rowVersion());
        assertTrue(reviews.readiness(7L).eligible());
        assertEquals("PRD012-QUALITY-1", reviews.readiness(7L).policyVersion());
        assertTrue(reviews.readiness(7L).checks().stream().filter(c -> c.code().equals("ANSWER")).allMatch(ReviewModels.Check::passed));
        assertTrue(reviews.unavailableIds(List.of(7L)).isEmpty());
        gate.enter();
        try { assertEquals("child", reviews.freezeParent(7L, 1L, null, proofs.basis(question)).approvalOperationId()); }
        finally { gate.leave(); }
        verify(mapper, times(1)).changeState(eq(7L), anyLong(), anyString(), anyString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"AUTHORED", "EXTRACTED", "UNKNOWN"})
    void ordinaryApprovalDoesNotRequireSourceAndStillNeedsContentReview(String creationKind) {
        question.setCreationKind(creationKind);
        question.setAnswerHtml("<p>5</p>");
        when(mapper.facts(7L)).thenReturn(List.of(new ReviewModels.Fact("CONTENT", "7", "question-content")));

        var ready = reviews.readiness(7L);
        assertTrue(ready.canApprove());
        assertFalse(ready.checks().stream().anyMatch(check -> "ORIGIN".equals(check.code())));
        assertEquals(400, assertThrows(ServiceException.class, () -> reviews.act(7L, "APPROVE",
                new ReviewModels.Command("missing-review", 0L, "查看材料", false, null, ready.contentHash()))).getCode());

        var receipt = reviews.act(7L, "APPROVE", command("approved-without-source", 0L));
        var approved = reviews.readiness(7L);
        assertEquals(receipt.operationId(), approved.approvalReceipt().operationId());
        assertTrue(approved.eligible());
        assertEquals(approved.contentHash(), approved.approvalBasisHash());
        gate.enter();
        try {
            var frozen = reviews.freezeParent(7L, 1L, null, approved.contentHash());
            assertEquals(receipt.operationId(), frozen.approvalOperationId());
            assertEquals(approved.contentHash(), frozen.contentHash());
            assertEquals(409, assertThrows(ServiceException.class,
                    () -> reviews.freezeParent(7L, 0L, null, approved.contentHash())).getCode());
        } finally { gate.leave(); }
    }

    @Test void publicationReadinessReportsMissingCatalogMetadataAndStillNeedsFrozenAncestryForDerivedQuestions() {
        question.setCreationKind("DERIVED");
        when(questions.selectKpIds(7L)).thenReturn(List.of());
        SecurityContextHolder.clearContext();

        var readiness = reviews.publicationReadiness(7L);
        assertFalse(readiness.canApprove());
        assertEquals(List.of("KNOWLEDGE_POINT", "CHAPTER", "ORIGIN"), readiness.checks().stream()
                .filter(check -> !check.passed()).map(ReviewModels.Check::code).toList());
        assertEquals(409, assertThrows(ServiceException.class, () -> bridge.lineageEvidence(7L)).getCode());
        verify(mapper, never()).changeState(anyLong(), anyLong(), anyString(), anyString());
    }

    @Test void replayPreservesOriginalVersionAndLedgerBytesAndDifferentActorCannotContinue() throws Exception {
        var command = command("stable-child", 0L);
        bridge.approveOrReuse(context, "sale", 7L, command);
        Path prepared;
        try (var files = Files.list(directory)) { prepared = files.filter(p -> p.toString().endsWith(".prepare.json")).findFirst().orElseThrow(); }
        byte[] original = Files.readAllBytes(prepared);
        assertEquals("APPROVED", bridge.approveOrReuse(context, "sale", 7L, command).mode());
        assertArrayEquals(original, Files.readAllBytes(prepared));
        assertEquals("CONFIRMED", bridge.lookup("stable-child").terminal().outcome());
        login("another-teacher", Set.of("knowledge:publication:sale", "knowledge:question:approve"));
        assertEquals(409, assertThrows(ServiceException.class,
                () -> bridge.approveOrReuse(context, "sale", 7L, command)).getCode());
        verify(mapper, times(1)).changeState(eq(7L), anyLong(), anyString(), anyString());
    }

    @Test void oldReadyApprovalCanBeReusedWithSalePermissionAlone() {
        question.setAnswerHtml("<p>5</p>");
        reviews.act(7L, "APPROVE", command("old-approved", 0L));
        login("seller", Set.of("knowledge:publication:sale"));
        var result = bridge.approveOrReuse(context, "sale", 7L, command("unused-child", 1L));
        assertEquals("REUSED", result.mode());
        assertEquals(KbReviewService.POLICY, result.evidence().policyVersion());
        assertNull(ledger.prepared("unused-child"));
        verify(mapper, times(1)).changeState(eq(7L), anyLong(), anyString(), anyString());
    }

    @Test void draftNeedsBothPermissionsAndRealPublicationValidation() {
        login("seller", Set.of("knowledge:publication:sale"));
        assertEquals(403, assertThrows(ServiceException.class,
                () -> bridge.approveOrReuse(context, "sale", 7L, command("child", 0L))).getCode());
        login("teacher", Set.of("knowledge:publication:sale", "knowledge:question:approve"));
        doThrow(new ServiceException("不属于题单", 409)).when(validator).validateApproval(eq(context), eq("sale"), eq(7L), any());
        assertEquals(409, assertThrows(ServiceException.class,
                () -> bridge.approveOrReuse(context, "sale", 7L, command("child", 0L))).getCode());
        verify(mapper, never()).changeState(anyLong(), anyLong(), anyString(), anyString());
        assertTrue(ledger.operations().isEmpty());
    }

    @Test void absentValidatorAndOuterTransactionFailClosed() {
        var empty = new StaticListableBeanFactory().getBeanProvider(PublicationReviewContextValidator.class);
        var unavailable = new KbPublicationReviewBridge(reviews, ledger, gate, proofs, empty);
        assertEquals(503, assertThrows(ServiceException.class, () -> unavailable.inspect(context, 7L)).getCode());
        TransactionSynchronizationManager.setActualTransactionActive(true);
        assertThrows(IllegalStateException.class, () -> bridge.approveOrReuse(context, "sale", 7L, command("child", 0L)));
        assertTrue(ledger.operations().isEmpty());
    }

    @Test void publicationQuantityExceptionAllowsAbsentAnswerButNotCandidateOrOrdinaryBypass() {
        question.setQuestionType("CALCULATION");
        var ordinary = new ReviewModels.ExceptionCommand("strict-proof", "真实一道计算题", 7L, 0L, null, null, null);
        assertEquals(409, assertThrows(ServiceException.class, () -> proofs.grant(ordinary)).getCode());
        var contextual = new ReviewModels.ExceptionCommand("publication-proof", "真实一道计算题", 7L, 0L, null, null, null, context);
        var proof = proofs.grant(contextual);
        assertEquals("PRD012-QUALITY-1", proof.policyVersion());
        assertEquals(proof, proofs.grant(contextual));
        verify(validator, atLeastOnce()).validateException(context, 7L);
        assertTrue(bridge.inspect(context, 7L).canApprove());
        bridge.approveOrReuse(context, "sale", 7L, command("small-child", 0L));
        assertTrue(reviews.readiness(7L).eligible());
        var candidate = new ReviewModels.ExceptionCommand("candidate", "candidate", null, null, "run", "candidate", "hash", context);
        assertEquals(400, assertThrows(ServiceException.class, () -> proofs.grant(candidate)).getCode());
    }

    @Test void legacyQuantityExceptionIdentityStillMatchesOldRequestSerialization() {
        question.setQuestionType("CALCULATION"); question.setAnswerHtml("<p>5</p>");
        var command = new ReviewModels.ExceptionCommand("old-key", "真实一道题", 7L, 0L, null, null, null);
        var oldShape = new OldExceptionCommand("old-key", "真实一道题", 7L, 0L, null, null, null);
        String expected = KbReviewLedger.hash(JSON.toJSONBytes(List.of("teacher", oldShape)));
        assertEquals(expected, proofs.grant(command).requestHash());
        assertEquals(expected, proofs.grant(command).requestHash());
    }

    @Test void unknownPolicyDoesNotCreateUsableProjection() {
        var before = new ReviewModels.Snapshot("7", "0", "DRAFT", KbQuestionFingerprint.content(question), mapper.facts(7L));
        var after = new ReviewModels.Snapshot("7", "1", "READY", before.contentHash(), before.facts());
        ledger.prepare(new ReviewModels.Prepared("unknown", "a".repeat(64), "APPROVE", "teacher", "test", "UNRECOGNIZED", before, after, null));
        ledger.finish("unknown", "CONFIRMED"); question.setStatus("READY"); question.setRowVersion(1L);
        assertEquals("[]", reviews.approvalJson());
        assertFalse(reviews.readiness(7L).eligible());
    }

    @Test void corruptBindingStillClosesProjectionForAnApprovalWithoutAncestry() throws Exception {
        bridge.approveOrReuse(context, "sale", 7L, command("ordinary", 0L));
        assertEquals(1, JSON.parseArray(reviews.approvalJson(), ReviewModels.Approval.class).size());
        assertEquals(reviews.approvalJson(), reviews.approvalJson(List.of(42L, 7L, 7L)));
        assertEquals("[]", reviews.approvalJson(List.of(42L)));
        Files.writeString(directory.resolve("c".repeat(64) + ".binding.json"), "broken");
        assertEquals(503, assertThrows(ServiceException.class, () -> reviews.approvalJson(List.of(42L))).getCode());
    }

    @Test void presentButIncompleteGroupedAnswerStillBlocksPublicationApproval() {
        question.setUnitKind("GROUP");
        question.setStemHtml("<div data-kb-role='group' data-columns='2'><div data-item-key='a'>2+3</div><div data-item-key='b'>3+4</div></div>");
        question.setAnswerHtml("<div data-kb-role='group' data-columns='2'><div data-item-key='a'>5</div><div data-item-key='b'></div></div>");
        assertFalse(bridge.inspect(context, 7L).canApprove());
        assertEquals(409, assertThrows(ServiceException.class,
                () -> bridge.approveOrReuse(context, "sale", 7L, command("incomplete", 0L))).getCode());
        verify(mapper, never()).changeState(anyLong(), anyLong(), anyString(), anyString());
    }

    @Test void uncertainChildReceiptIsNotRetriedOrReportedAsSuccessful() {
        var before = new ReviewModels.Snapshot("7", "0", "DRAFT", KbQuestionFingerprint.content(question), mapper.facts(7L));
        var after = new ReviewModels.Snapshot("7", "1", "READY", before.contentHash(), before.facts());
        ledger.prepare(new ReviewModels.Prepared("uncertain", "a".repeat(64), "APPROVE", "teacher", "test", ReviewPolicies.PUBLICATION, before, after, null));
        question.setRowVersion(8L);
        assertEquals(503, assertThrows(ServiceException.class, () -> bridge.lookup("uncertain")).getCode());
        assertNull(ledger.terminal("uncertain"));
        verify(mapper, never()).changeState(anyLong(), anyLong(), anyString(), anyString());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void multiQuestionObservationBoundsInventoryScansAndPreservesReadinessAndLineage(boolean preparing) {
        bridge.approveOrReuse(context, "sale", 7L, command("observed-ready", 0L));
        List<Long> ids = LongStream.rangeClosed(7, 30).boxed().toList();
        for (Long id : ids.subList(1, ids.size())) {
            KbQuestion item = new KbQuestion();
            item.setId(id); item.setRowVersion(0L); item.setStatus("DRAFT");
            item.setSubject("MATH"); item.setContentKind("EXERCISE"); item.setQuestionType("CHOICE");
            item.setCreationKind(id == 8L ? "DERIVED" : "EXTRACTED");
            item.setStemHtml("<p>2+3是多少？</p>"); item.setAnswerHtml("<p>5</p>");
            when(questions.selectById(id)).thenReturn(item);
            when(mapper.facts(id)).thenReturn(List.of());
            if (id == 9L) {
                item.setKpIds(List.of()); item.setAssetIds(List.of());
                String digest = KbQuestionFingerprint.content(item);
                var before = new ReviewModels.Snapshot("9", "0", "DRAFT", digest, List.of());
                var after = new ReviewModels.Snapshot("9", "1", "READY", digest, List.of());
                ledger.prepare(new ReviewModels.Prepared("second-approved", "b".repeat(64), "APPROVE", "teacher",
                        "confirmed source", ReviewPolicies.PUBLICATION, before, after, null));
                ledger.finish("second-approved", "CONFIRMED");
                item.setRowVersion(1L); item.setStatus("READY");
            }
        }
        doAnswer(call -> {
            List<Long> requested = call.getArgument(0);
            return JSON.parseArray(call.getArgument(1), ReviewModels.Approval.class).stream()
                    .map(approval -> Long.valueOf(approval.questionId()))
                    .filter(requested::contains).toList();
        }).when(mapper).usableIds(anyList(), anyString());
        List<ReviewModels.Readiness> expected = ids.stream().map(reviews::publicationReadiness).toList();
        clearInvocations(ledger, validator, mapper);

        var closed = bridge.observe(context, preparing, ids, observation -> {
            assertTrue(gate.held());
            assertEquals(expected, ids.stream().map(observation::readiness).toList());
            assertTrue(expected.get(0).eligible());
            assertFalse(expected.get(1).canApprove());
            assertTrue(expected.get(2).eligible());
            assertEquals(409, assertThrows(ServiceException.class, () -> observation.lineageEvidence(8L)).getCode());
            assertNull(observation.lineageEvidence(7L));
            assertEquals(400, assertThrows(ServiceException.class, () -> observation.readiness(31L)).getCode());
            return observation;
        });

        verify(ledger, times(2)).generation();
        verify(mapper).usableIds(eq(List.of(7L, 9L)), anyString());
        verify(mapper, times(1)).usableIds(anyList(), anyString());
        if (preparing) {
            for (Long id : ids) { verify(validator).validateCheck(context, id); }
        } else {
            verifyNoInteractions(validator);
        }
        assertThrows(IllegalStateException.class, () -> closed.readiness(7L));
        assertFalse(gate.held());
        verify(mapper, never()).changeState(anyLong(), anyLong(), anyString(), anyString());
    }

    @Test void nonPreparingObservationRejectsUnresolvedApprovalsWithoutWritingThem() {
        var before = new ReviewModels.Snapshot("7", "0", "DRAFT", KbQuestionFingerprint.content(question), mapper.facts(7L));
        var after = new ReviewModels.Snapshot("7", "1", "READY", before.contentHash(), before.facts());
        ledger.prepare(new ReviewModels.Prepared("unresolved", "a".repeat(64), "APPROVE", "teacher", "test",
                ReviewPolicies.PUBLICATION, before, after, null));

        assertEquals(503, assertThrows(ServiceException.class,
                () -> bridge.observe(context, false, List.of(7L), observed -> observed.readiness(7L))).getCode());
        assertNull(ledger.terminal("unresolved"));
        assertFalse(gate.held());
        verify(mapper, never()).changeState(anyLong(), anyLong(), anyString(), anyString());
    }

    @Test void observationRejectsAnOutOfBandLedgerChangeBeforeReturning() {
        assertEquals(503, assertThrows(ServiceException.class,
                () -> bridge.observe(context, false, List.of(7L), observed -> {
                    var readiness = observed.readiness(7L);
                    try {
                        Files.writeString(directory.resolve("c".repeat(64) + ".binding.json"), "broken");
                    } catch (java.io.IOException e) { throw new AssertionError(e); }
                    return readiness;
                })).getCode());
        assertFalse(gate.held());
    }

    @Test void competingQuestionReadProceedsAfterAnExceptionalObservationReleasesTheGate() throws Exception {
        var insideObservation = new CountDownLatch(1);
        var questionStarted = new CountDownLatch(1);
        var exitObservation = new CountDownLatch(1);
        var callers = Executors.newFixedThreadPool(2);
        try {
            var release = callers.submit(() -> bridge.observe(context, false, List.of(7L), observed -> {
                observed.readiness(7L);
                insideObservation.countDown();
                try {
                    if (!exitObservation.await(5, TimeUnit.SECONDS)) { throw new AssertionError("Observation was not released"); }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt(); throw new AssertionError(e);
                }
                throw new ServiceException("校验依赖暂不可用", 503);
            }));
            assertTrue(insideObservation.await(5, TimeUnit.SECONDS));
            var readQuestion = callers.submit(() -> {
                questionStarted.countDown();
                return reviews.readiness(7L);
            });
            assertTrue(questionStarted.await(5, TimeUnit.SECONDS));
            assertThrows(TimeoutException.class, () -> readQuestion.get(200, TimeUnit.MILLISECONDS));
            exitObservation.countDown();
            var failure = assertThrows(ExecutionException.class, () -> release.get(5, TimeUnit.SECONDS));
            assertEquals(503, assertInstanceOf(ServiceException.class, failure.getCause()).getCode());
            assertEquals("7", readQuestion.get(5, TimeUnit.SECONDS).questionId());
        } finally {
            exitObservation.countDown();
            callers.shutdownNow();
        }
    }

    private ReviewModels.Command command(String identity, Long version) {
        return new ReviewModels.Command(identity, version, "已核对当前完整内容与真实关联", true, null, proofs.basis(question));
    }

    private static void login(String username, Set<String> permissions) {
        SysUser user = new SysUser(); user.setUserId(42L); user.setUserName(username);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new LoginUser(42L, null, user, permissions), null, List.of()));
    }

    private record OldExceptionCommand(String operationId, String reason, Long questionId,
            Long expectedRowVersion, String runId, String candidateKey, String candidateHash) { }
}
