package com.ruoyi.knowledge.growth;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.domain.KbKp;
import com.ruoyi.knowledge.dto.KbKpOutlineBinding;
import com.ruoyi.knowledge.growth.GrowthDefinitionStore.Chapter;
import com.ruoyi.knowledge.growth.GrowthDefinitionStore.ExistingMethod;
import com.ruoyi.knowledge.growth.GrowthDefinitionStore.ExistingPoint;
import com.ruoyi.knowledge.growth.GrowthDefinitions.Method;
import com.ruoyi.knowledge.growth.GrowthDefinitions.Point;
import com.ruoyi.knowledge.growth.GrowthDefinitions.Request;
import com.ruoyi.knowledge.mapper.KbReviewMapper;
import com.ruoyi.knowledge.search.TeachingEvidence;
import com.ruoyi.knowledge.service.IKbKpService;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class GrowthDefinitionsTest {
    private final GrowthDefinitionStore store = mock(GrowthDefinitionStore.class);
    private final TeachingEvidence teaching = mock(TeachingEvidence.class);
    private final KbReviewMapper impact = mock(KbReviewMapper.class);
    private final IKbKpService points = mock(IKbKpService.class);
    private final GrowthDefinitions service = new GrowthDefinitions(store, points, impact, teaching);
    private static final String REF = "growth:v1:" + "f".repeat(64);
    private static final String REVIEWER = "growth-independent-v1";
    private static final Point POINT = new Point(12L, 0L, "差的变化", null);
    private static final Method METHOD = new Method(13L, 1L, "MATH_DIFF", "差不变法", null, null, null);
    private static final Method NEW = new Method(null, null, "MATH_DIFF", "差不变法",
            "两量同增或同减", "差不变可由相减说明", "不同增量不可套用");
    private static final ExistingPoint LINKED = new ExistingPoint(12, 0, true);
    private static final ExistingMethod KNOWN = new ExistingMethod(13, 1);
    private static final Request REQUEST = req(POINT, METHOD);

    private static Request req(Point p, Method m) { return new Request("MATH", 9L, 5L, 101L, 3L, p, m); }
    private GrowthDefinitions.Result apply(Request r) { return service.resolve(r, "operator", REVIEWER, REF); }

    @Test void rejectsInvalidVersionOrMissingBoundaryOrSelfReviewBeforeLock() {
        assertThrows(ServiceException.class, () -> apply(req(new Point(12L, null, "旧点", null), METHOD)));
        assertThrows(ServiceException.class, () -> apply(req(POINT, new Method(null, null,
                "MATH_DIFF", "差不变法", "条件", "推理", null))));
        assertEquals(403, assertThrows(ServiceException.class,
                () -> service.resolve(REQUEST, REVIEWER, REVIEWER, REF)).getCode());
        verifyNoInteractions(store, points, teaching);
    }

    @Test void exactReuseDoesNotWriteOrRepublish() {
        when(store.chapter(REQUEST)).thenReturn(new Chapter(3));
        when(store.point(REQUEST)).thenReturn(LINKED);
        when(store.method(REQUEST)).thenReturn(KNOWN);
        when(store.bound(REQUEST, new Chapter(3), LINKED, KNOWN)).thenReturn(true);
        var result = apply(REQUEST);
        assertEquals(12, result.kpId());
        assertEquals(13, result.methodId());
        assertFalse(result.methodCreated());
        assertFalse(result.pointCreated());
        verify(store, never()).bind(any(), any(), any(), any(), any());
        verifyNoInteractions(points, teaching);
    }

    @Test void stalePlanCanOnlyRecoverItsOwnExactReadback() {
        var chapter = new Chapter(4);
        var point = new ExistingPoint(12, 1, true);
        when(store.chapter(REQUEST)).thenReturn(chapter);
        when(store.point(REQUEST)).thenReturn(point);
        when(store.method(REQUEST)).thenReturn(KNOWN);
        assertThrows(ServiceException.class, () -> apply(REQUEST));
        when(store.reviewed(REQUEST, chapter, point, KNOWN, REF)).thenReturn(true);
        var result = apply(REQUEST);
        assertEquals(4, result.nodeVersion());
        assertEquals(1, result.kpVersion());
        verify(store, never()).bind(any(), any(), any(), any(), any());
        verifyNoInteractions(points, teaching);
    }

    @Test void newPointAndMethodCommitOnlyAfterIndependentApprovalAndReadback() {
        var r = req(new Point(null, null, "差的变化", "能判断两个数的差如何变化"), NEW);
        when(store.chapter(r)).thenReturn(new Chapter(3), new Chapter(4));
        when(store.point(r)).thenReturn(null, LINKED);
        when(store.method(r)).thenReturn(null, KNOWN);
        when(points.create(any())).thenAnswer(inv -> {
            KbKp saved = inv.getArgument(0);
            assertEquals("operator", saved.getCreateBy());
            assertEquals(REF, saved.getRemark());
            assertEquals(List.of(101L), saved.getChapterBindings().get(0).nodeIds());
            saved.setId(12L);
            saved.setRowVersion(0L);
            return saved;
        });
        when(teaching.propose(anyMap(), eq("operator"))).thenReturn(new TeachingEvidence.Receipt("13", 1, "PENDING", false));
        when(teaching.review(eq("13"), anyMap(), eq(REVIEWER)))
                .thenReturn(new TeachingEvidence.Receipt("13", 1, "VERIFIED", false));
        when(store.reviewed(r, new Chapter(4), LINKED, KNOWN, REF)).thenReturn(true);
        var result = apply(r);
        assertTrue(result.pointCreated());
        assertTrue(result.methodCreated());
        verify(store).bind(r, new Chapter(4), LINKED, KNOWN, REF);
    }

    @Test void failedMethodReviewDoesNotAttemptBinding() {
        var r = req(POINT, NEW);
        when(store.chapter(r)).thenReturn(new Chapter(3));
        when(store.point(r)).thenReturn(LINKED);
        when(teaching.propose(anyMap(), anyString())).thenReturn(new TeachingEvidence.Receipt("54",1,"PENDING",false));
        when(teaching.review(anyString(), anyMap(), anyString()))
                .thenReturn(new TeachingEvidence.Receipt("54", 1, "REJECTED", false));
        assertThrows(ServiceException.class, () -> apply(r));
        verify(store, never()).bind(any(), any(), any(), any(), any());
    }

    private void existingPoint() {
        KbKp old = new KbKp();
        old.setId(12L);
        old.setName(POINT.name());
        old.setRowVersion(0L);
        old.setSubject("MATH");
        old.setOutlineIds(List.of(9L, 88L));
        var previous = new KbKpOutlineBinding();
        previous.setOutlineId(9L);
        previous.setNodeId(99L);
        old.setOutlineBindings(List.of(previous));
        when(points.get(12L)).thenReturn(old);
        when(store.chapter(REQUEST)).thenReturn(new Chapter(3), new Chapter(4));
        when(store.point(REQUEST)).thenReturn(new ExistingPoint(12, 0, false), new ExistingPoint(12, 1, true));
        when(store.method(REQUEST)).thenReturn(KNOWN);
    }

    @Test void addingPositionPreservesOtherChaptersAndHierarchy() {
        existingPoint();
        when(points.update(any())).thenAnswer(inv -> {
            KbKp patch = inv.getArgument(0);
            assertEquals(List.of(9L, 88L), patch.getOutlineIds());
            assertEquals(List.of(99L, 101L), patch.getChapterBindings().get(0).nodeIds());
            assertNull(patch.getParentId());
            assertNull(patch.getNestedIds());
            assertNull(patch.getComponentIds());
            patch.setRowVersion(1L);
            return patch;
        });
        when(store.reviewed(REQUEST, new Chapter(4), new ExistingPoint(12, 1, true), KNOWN, REF)).thenReturn(true);
        assertEquals(1, apply(REQUEST).kpVersion());
    }

    @Test void readyQuestionOnRelatedPointIsNeverDemoted() {
        existingPoint();
        when(impact.relatedKpIds(12L)).thenReturn(List.of(19L));
        when(impact.impacted("KP", 19L, 1001)).thenReturn(List.of(99L));
        when(impact.readyIds(List.of(99L))).thenReturn(List.of(99L));
        assertEquals(409, assertThrows(ServiceException.class, () -> apply(REQUEST)).getCode());
        verify(points, never()).update(any());
        verifyNoInteractions(teaching);
    }
}
