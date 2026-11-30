package com.ruoyi.knowledge.review;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ruoyi.knowledge.domain.KbOutlineNode;
import com.ruoyi.knowledge.mapper.KbOutlineNodeMapper;
import com.ruoyi.knowledge.mapper.KbReviewMapper;
import com.ruoyi.knowledge.service.impl.KbOutlineServiceImpl;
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

    private final KbOutlineNodeMapper nodes = mock(KbOutlineNodeMapper.class);
    private final KbReviewMapper reviews = mock(KbReviewMapper.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final KbQualityWriteAspect aspect = new KbQualityWriteAspect(new KbReviewGate(),
            mock(KbReviewService.class), reviews, nodes, transactions);

    @BeforeEach
    void setupTransaction() {
        when(transactions.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());
    }

    @Test
    void attachingAnUnusedPointToAnEmptyChapterDoesNotDraftOtherChapters() throws Throwable {
        when(nodes.selectById(NODE)).thenReturn(chapter("测量", null, 0, List.of()));
        KbOutlineNode request = chapter(" 测量 ", 0L, null, List.of(11L));
        when(reviews.impacted(eq("NODE"), eq(NODE), anyInt())).thenReturn(List.of());

        assertEquals(List.of(), update(request).getAffectedQuestionIds());
        verify(reviews, never()).draft(anyList(), anyString());
        verify(reviews, never()).impacted(eq("OUTLINE"), anyLong(), anyInt());
    }

    @Test
    void rebindingChapterPointsDraftsOnlyPreviousAndCurrentChapterDependents() throws Throwable {
        when(nodes.selectById(NODE)).thenReturn(chapter("测量", 3L, 2, List.of(11L, 12L)));
        KbOutlineNode request = chapter("测量", 3L, 2, List.of(11L, 13L));
        // A retained binding still has the updated chapter row version in its approval facts.
        when(reviews.impacted(eq("NODE"), eq(NODE), anyInt()))
                .thenReturn(List.of(21L, 22L)).thenReturn(List.of(21L, 23L));

        assertEquals(List.of("21", "22", "23"), update(request).getAffectedQuestionIds());
        verify(reviews).draft(eq(List.of(21L, 22L, 23L)), anyString());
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
