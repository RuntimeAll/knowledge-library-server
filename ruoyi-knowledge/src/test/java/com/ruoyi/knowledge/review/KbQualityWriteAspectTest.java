package com.ruoyi.knowledge.review;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.domain.KbOccurrence;
import com.ruoyi.knowledge.domain.KbOutline;
import com.ruoyi.knowledge.domain.KbOutlineNode;
import com.ruoyi.knowledge.domain.KbSource;
import com.ruoyi.knowledge.dto.KbQuestionQuery;
import com.ruoyi.knowledge.mapper.KbOutlineMapper;
import com.ruoyi.knowledge.mapper.KbOutlineNodeMapper;
import com.ruoyi.knowledge.mapper.KbReviewMapper;
import com.ruoyi.knowledge.service.impl.KbOutlineServiceImpl;
import com.ruoyi.knowledge.service.impl.KbSourceServiceImpl;
import java.util.List;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.Signature;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

class KbQualityWriteAspectTest {
    private static final long OUTLINE = 1L;
    private static final long NODE = 2L;

    private final KbOutlineMapper outlines = mock(KbOutlineMapper.class);
    private final KbOutlineNodeMapper nodes = mock(KbOutlineNodeMapper.class);
    private final KbReviewMapper reviews = mock(KbReviewMapper.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final KbReviewGate gate = new KbReviewGate();
    private final KbQualityWriteAspect aspect = new KbQualityWriteAspect(gate,
            mock(KbReviewService.class), reviews, outlines, nodes, transactions);

    @BeforeEach
    void setupTransaction() {
        when(transactions.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());
    }

    @Test
    void onlyExplicitMaintenanceLookupCanReadWithoutTakingTheQualityGate() throws Throwable {
        var lookup = mock(KbQualityRead.class);
        when(lookup.allowExplicitMaintenanceLookup()).thenReturn(true);
        var guarded = mock(KbQualityRead.class);
        var query = new KbQuestionQuery();
        query.setIds(List.of(31L));
        query.setPurpose("MAINTENANCE");
        var invocation = mock(ProceedingJoinPoint.class);
        when(invocation.getArgs()).thenReturn(new Object[]{query});
        when(invocation.proceed()).thenAnswer(call -> gate.held());

        assertEquals(false, aspect.read(invocation, lookup));
        assertEquals(true, aspect.read(invocation, guarded));

        query.setPurpose("NORMAL");
        assertEquals(true, aspect.read(invocation, lookup));

        query.setPurpose("MAINTENANCE");
        query.setIds(null);
        assertEquals(true, aspect.read(invocation, lookup));
        assertFalse(gate.held());
    }

    @Test
    void attachingAnUnusedPointToAnEmptyChapterDoesNotDraftOtherChapters() throws Throwable {
        when(nodes.selectById(NODE)).thenReturn(chapter("测量", null, 0, List.of()));
        KbOutlineNode request = chapter(" 测量 ", 0L, null, List.of(11L));
        when(reviews.impacted(eq("KP"), eq(11L), anyInt())).thenReturn(List.of());

        assertEquals(List.of(), update(request).getAffectedQuestionIds());
        verify(reviews, never()).draft(anyList(), anyString());
        verify(reviews, never()).impacted(eq("OUTLINE"), anyLong(), anyInt());
    }

    @Test
    void appendingOnePointOnlyInvalidatesQuestionsThatUseTheAddedPoint() throws Throwable {
        when(nodes.selectById(NODE)).thenReturn(chapter("测量", 3L, 2, List.of(11L, 12L)));
        when(nodes.selectKpIds(NODE)).thenReturn(List.of(11L, 12L));
        when(reviews.impacted(eq("KP"), eq(13L), anyInt())).thenReturn(List.of(31L));
        KbOutlineNode request = chapter("测量", 3L, 2, List.of(11L, 12L, 13L));

        assertEquals(List.of("31"), update(request).getAffectedQuestionIds());
        verify(reviews).draft(eq(List.of(31L)), anyString());
        verify(reviews, never()).impacted(eq("NODE"), anyLong(), anyInt());
        verify(reviews, never()).impacted(eq("KP"), eq(11L), anyInt());
        verify(reviews, never()).impacted(eq("KP"), eq(12L), anyInt());
    }

    @Test
    void rebindingChapterPointsDraftsDependentsOfRemovedAndAddedPoints() throws Throwable {
        when(nodes.selectById(NODE)).thenReturn(chapter("测量", 3L, 2, List.of(11L, 12L)));
        KbOutlineNode request = chapter("测量", 3L, 2, List.of(11L, 13L));
        when(nodes.selectKpIds(NODE)).thenReturn(List.of(11L, 12L));
        when(reviews.impacted(eq("KP"), eq(12L), anyInt())).thenReturn(List.of(22L));
        when(reviews.impacted(eq("KP"), eq(13L), anyInt())).thenReturn(List.of(23L));

        assertEquals(List.of("22", "23"), update(request).getAffectedQuestionIds());
        verify(reviews).draft(eq(List.of(22L, 23L)), anyString());
        verify(reviews, never()).impacted(eq("KP"), eq(11L), anyInt());
        verify(reviews, never()).impacted(eq("OUTLINE"), anyLong(), anyInt());
    }

    @Test
    void renamingAChapterRetainsTheOutlineWideEffect() throws Throwable {
        when(nodes.selectById(NODE)).thenReturn(chapter("测量", 3L, 2, List.of(11L)));
        KbOutlineNode request = chapter("科学测量", 3L, 2, List.of(11L));
        when(reviews.impacted(eq("OUTLINE"), eq(OUTLINE), anyInt())).thenReturn(List.of(21L, 31L));

        assertEquals(List.of("21", "31"), update(request).getAffectedQuestionIds());
        verify(reviews).draft(eq(List.of(21L, 31L)), anyString());
        verify(reviews, never()).impacted(eq("NODE"), anyLong(), anyInt());
    }

    @Test
    void verifiedEditionMetadataDoesNotLoadOrDraftDependentQuestions() throws Throwable {
        KbOutline current = textbook("DRAFT", null);
        KbOutline request = textbook("CONFIRMED", "2025版");
        request.setCatalogSource("新版教材目录");
        when(outlines.selectById(OUTLINE)).thenReturn(current);

        assertEquals(List.of(), updateOutline(request).getAffectedQuestionIds());
        verify(reviews, never()).impacted(anyString(), anyLong(), anyInt());
        verify(reviews, never()).draft(anyList(), anyString());
    }

    @Test
    void changingAnEstablishedEditionStillInvalidatesDependentApprovals() throws Throwable {
        when(outlines.selectById(OUTLINE)).thenReturn(textbook("DRAFT", "2024版"));
        when(reviews.impacted(eq("OUTLINE"), eq(OUTLINE), anyInt())).thenReturn(List.of(21L));

        assertEquals(List.of("21"), updateOutline(textbook("CONFIRMED", "2025版")).getAffectedQuestionIds());
        verify(reviews).draft(eq(List.of(21L)), anyString());
    }

    @Test
    void staleUpdatesAndScopeChangesAreNotVerificationOnly() {
        KbOutline current = textbook("DRAFT", null);
        KbOutline request = textbook("CONFIRMED", "2025版");
        request.setGrade("G8");
        assertFalse(KbOutlineVerification.completes(current, request));
        request.setGrade("G7");
        request.setRowVersion(1L);
        assertFalse(KbOutlineVerification.completes(current, request));
    }

    @Test
    void addingAnOccurrenceUsesOnlyTheInsertedIdEvenIfTheCallerSuppliesASiblingId() throws Throwable {
        KbOccurrence request = occurrence(19L, 41L);
        KbOccurrence saved = occurrence(20L, 41L);
        ProceedingJoinPoint invocation = sourceInvocation("createOccurrence", request);
        when(invocation.proceed()).thenReturn(saved);
        when(reviews.impacted("OCCURRENCE", 20L, 1001)).thenReturn(List.of(41L, 42L, 43L));

        assertEquals(saved, aspect.write(invocation, sourceQualityWrite("createOccurrence", KbOccurrence.class)));
        var ordered = inOrder(invocation, reviews);
        ordered.verify(invocation).proceed();
        ordered.verify(reviews).impacted("OCCURRENCE", 20L, 1001);
        ordered.verify(reviews).draft(eq(List.of(41L, 42L, 43L)), anyString());
        verify(reviews, never()).impacted(eq("OCCURRENCE"), eq(19L), anyInt());
        verify(reviews, never()).impacted(eq("SOURCE"), anyLong(), anyInt());
    }

    @Test
    void updatingAnOccurrenceUsesBothPersistedScopesAndDeduplicatesSharedDescendants() throws Throwable {
        KbOccurrence request = occurrence(20L, 51L);
        ProceedingJoinPoint invocation = sourceInvocation("updateOccurrence", request);
        when(invocation.proceed()).thenReturn(request);
        when(reviews.impacted("OCCURRENCE", 20L, 1001))
                .thenReturn(List.of(41L, 43L), List.of(43L, 51L));

        aspect.write(invocation, sourceQualityWrite("updateOccurrence", KbOccurrence.class));

        var ordered = inOrder(invocation, reviews);
        ordered.verify(reviews).impacted("OCCURRENCE", 20L, 1001);
        ordered.verify(invocation).proceed();
        ordered.verify(reviews).impacted("OCCURRENCE", 20L, 1001);
        ordered.verify(reviews).draft(eq(List.of(41L, 43L, 51L)), anyString());
        verify(reviews, never()).impacted(eq("SOURCE"), anyLong(), anyInt());
        verify(reviews, never()).impacted(eq("QUESTION"), anyLong(), anyInt());
    }

    @Test
    void refusedOccurrenceRebindingDoesNotDraftEitherTree() throws Throwable {
        KbOccurrence request = occurrence(20L, 51L);
        ProceedingJoinPoint invocation = sourceInvocation("updateOccurrence", request);
        when(invocation.proceed()).thenThrow(new ServiceException("出处不能改挂到另一来源或题目", 400));
        when(reviews.impacted("OCCURRENCE", 20L, 1001)).thenReturn(List.of(41L, 43L));

        var error = assertThrows(ServiceException.class, () ->
                aspect.write(invocation, sourceQualityWrite("updateOccurrence", KbOccurrence.class)));

        assertEquals(400, error.getCode());
        verify(reviews).impacted("OCCURRENCE", 20L, 1001);
        verify(reviews, never()).draft(anyList(), anyString());
    }

    @Test
    void deletingAnOccurrenceStillProtectsItsReviewedDescendants() throws Throwable {
        ProceedingJoinPoint invocation = sourceInvocation("deleteOccurrence", 20L);
        when(reviews.impacted("OCCURRENCE", 20L, 1001)).thenReturn(List.of(41L, 42L));
        when(reviews.readyIds(List.of(41L, 42L))).thenReturn(List.of(42L));

        var error = assertThrows(ServiceException.class, () ->
                aspect.write(invocation, sourceQualityWrite("deleteOccurrence", Long.class)));

        assertEquals(409, error.getCode());
        verify(invocation, never()).proceed();
        verify(reviews, never()).draft(anyList(), anyString());
    }

    @Test
    void editingSourceItselfStillDraftsEveryDependentTree() throws Throwable {
        KbSource source = new KbSource();
        source.setId(1784L);
        ProceedingJoinPoint invocation = sourceInvocation("update", source);
        when(invocation.proceed()).thenReturn(source);
        when(reviews.impacted("SOURCE", 1784L, 1001)).thenReturn(List.of(41L, 42L, 61L, 62L));

        aspect.write(invocation, sourceQualityWrite("update", KbSource.class));

        verify(reviews).draft(eq(List.of(41L, 42L, 61L, 62L)), anyString());
    }

    private static KbOccurrence occurrence(long id, long questionId) {
        var occurrence = new KbOccurrence();
        occurrence.setId(id);
        occurrence.setSourceId(1784L);
        occurrence.setQuestionId(questionId);
        return occurrence;
    }

    private static KbQualityWrite sourceQualityWrite(String method, Class<?> parameter) throws Exception {
        return KbSourceServiceImpl.class.getMethod(method, parameter).getAnnotation(KbQualityWrite.class);
    }

    private static ProceedingJoinPoint sourceInvocation(String method, Object input) {
        var invocation = mock(ProceedingJoinPoint.class);
        var signature = mock(Signature.class);
        when(signature.getName()).thenReturn(method);
        when(invocation.getSignature()).thenReturn(signature);
        when(invocation.getArgs()).thenReturn(new Object[]{input});
        return invocation;
    }

    private KbOutline updateOutline(KbOutline outline) throws Throwable {
        KbQualityWrite qualityWrite = KbOutlineServiceImpl.class
                .getMethod("update", KbOutline.class).getAnnotation(KbQualityWrite.class);
        ProceedingJoinPoint invocation = mock(ProceedingJoinPoint.class);
        Signature signature = mock(Signature.class);
        when(signature.getName()).thenReturn("update");
        when(invocation.getSignature()).thenReturn(signature);
        when(invocation.getArgs()).thenReturn(new Object[]{outline});
        when(invocation.proceed()).thenReturn(outline);
        return (KbOutline) aspect.write(invocation, qualityWrite);
    }

    private static KbOutline textbook(String status, String edition) {
        KbOutline result = new KbOutline();
        result.setId(OUTLINE);
        result.setRowVersion(2L);
        result.setCatalogKind("TEXTBOOK");
        result.setTextbookVersion("ZHEJIAO");
        result.setSubject("MATH");
        result.setGrade("G7");
        result.setTerm("SECOND");
        result.setStatus(status);
        result.setEdition(edition);
        return result;
    }

    private KbOutlineNode update(KbOutlineNode node) throws Throwable {
        KbQualityWrite qualityWrite = KbOutlineServiceImpl.class
                .getMethod("updateNode", KbOutlineNode.class).getAnnotation(KbQualityWrite.class);
        ProceedingJoinPoint invocation = mock(ProceedingJoinPoint.class);
        Signature signature = mock(Signature.class);
        when(signature.getName()).thenReturn("updateNode");
        when(invocation.getSignature()).thenReturn(signature);
        when(invocation.getArgs()).thenReturn(new Object[]{node});
        when(invocation.proceed()).thenReturn(node);
        return (KbOutlineNode) aspect.write(invocation, qualityWrite);
    }

    private static KbOutlineNode chapter(String title, Long parentId, Integer order, List<Long> points) {
        KbOutlineNode node = new KbOutlineNode();
        node.setId(NODE);
        node.setOutlineId(OUTLINE);
        node.setTitle(title);
        node.setParentId(parentId);
        node.setSortOrder(order);
        node.setKpIds(points);
        return node;
    }
}
