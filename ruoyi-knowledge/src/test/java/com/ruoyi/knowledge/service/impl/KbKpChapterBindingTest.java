package com.ruoyi.knowledge.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.domain.KbKp;
import com.ruoyi.knowledge.domain.KbOutline;
import com.ruoyi.knowledge.domain.KbOutlineNode;
import com.ruoyi.knowledge.dto.KbKpChapterBindingPatch;
import com.ruoyi.knowledge.dto.KbKpOutlineBinding;
import com.ruoyi.knowledge.mapper.KbKpMapper;
import com.ruoyi.knowledge.mapper.KbOutlineMapper;
import com.ruoyi.knowledge.mapper.KbOutlineNodeMapper;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import tools.jackson.databind.json.JsonMapper;

class KbKpChapterBindingTest {
    private final KbKpMapper points = mock(KbKpMapper.class);
    private final KbOutlineMapper outlines = mock(KbOutlineMapper.class);
    private final KbKpServiceImpl service = new KbKpServiceImpl(points, outlines, mock(KnowledgeDictionary.class));

    @BeforeEach
    void existingPoint() {
        when(points.lockById(1L)).thenReturn(point());
        when(points.selectById(1L)).thenReturn(point());
        when(points.update(any())).thenReturn(1);
        when(outlines.lockById(10L)).thenReturn(textbook(10L));
        when(outlines.lockById(20L)).thenReturn(textbook(20L));
        when(outlines.lockById(30L)).thenReturn(textbook(30L));
    }

    @Test
    void acceptsFullPrecisionIdsInJsonAndKeepsPatchOutOfResponse() throws Exception {
        JsonMapper json = new JsonMapper();
        KbKp input = json.readValue("""
                {"chapterBindings":[{"outlineId":"9223372036854775807","nodeIds":["9223372036854775806"]}]}
                """, KbKp.class);
        assertEquals(List.of(new KbKpChapterBindingPatch(Long.MAX_VALUE, List.of(Long.MAX_VALUE - 1))),
                input.getChapterBindings());
        org.junit.jupiter.api.Assertions.assertFalse(json.readTree(json.writeValueAsString(input)).has("chapterBindings"));
    }

    @Test
    void replacesOnlyChangedNodesInOneOutline() {
        KbKp request = point();
        request.setOutlineIds(List.of(10L, 20L));
        request.setChapterBindings(List.of(new KbKpChapterBindingPatch(10L, List.of(102L, 103L))));
        when(points.selectOutlineIds(1L)).thenReturn(List.of(10L, 20L));
        when(points.selectOutlineBindings(1L)).thenReturn(List.of(binding(10L, 101L), binding(10L, 102L), binding(20L, 201L)));
        when(points.selectChapterNodes(List.of(101L, 102L, 103L)))
                .thenReturn(List.of(node(10L, 101L), node(10L, 102L), node(10L, 103L)));

        service.update(request);

        verify(points).deleteChapterLinks(1L, List.of(101L));
        verify(points).insertChapterLinks(1L, List.of(103L));
        InOrder versions = inOrder(points, outlines);
        versions.verify(outlines).preserveNodeReviewStamp(10L, 101L, 2L);
        versions.verify(outlines).preserveNodeReviewStamp(10L, 103L, 2L);
        versions.verify(points).touchChapterNodes(List.of(101L, 103L), "chapter-tester");
        verify(outlines, never()).preserveNodeReviewStamp(10L, 102L, 2L);
        verify(points, never()).deleteOutline(any(), any());
    }

    @Test
    void clearsOldOutlineExplicitlyWhenMovingToNewOutline() {
        KbKp request = point();
        request.setOutlineIds(List.of(20L));
        request.setChapterBindings(List.of(new KbKpChapterBindingPatch(10L, List.of()),
                new KbKpChapterBindingPatch(20L, List.of(201L))));
        when(points.selectOutlineIds(1L)).thenReturn(List.of(10L));
        when(points.selectOutlineBindings(1L)).thenReturn(List.of(binding(10L, 101L)));
        when(points.selectChapterNodes(List.of(101L, 201L))).thenReturn(List.of(node(10L, 101L), node(20L, 201L)));

        service.update(request);

        InOrder order = inOrder(points);
        order.verify(points).lockGraph();
        order.verify(points).lockById(1L);
        order.verify(points).deleteChapterLinks(1L, List.of(101L));
        order.verify(points).deleteOutline(1L, 10L);
        order.verify(points).insertOutline(1L, 20L);
        order.verify(points).insertChapterLinks(1L, List.of(201L));
    }

    @Test
    void supportsSelectingChapterWhenCreatingPoint() {
        KbKp request = point();
        request.setOutlineIds(List.of(20L));
        request.setChapterBindings(List.of(new KbKpChapterBindingPatch(20L, List.of(201L))));
        when(points.insert(any())).thenAnswer(call -> {
            call.getArgument(0, KbKp.class).setId(1L);
            return 1;
        });
        when(points.selectChapterNodes(List.of(201L))).thenReturn(List.of(node(20L, 201L)));

        service.create(request);

        InOrder order = inOrder(points);
        order.verify(points).insert(request);
        order.verify(points).insertOutline(1L, 20L);
        order.verify(points).insertChapterLinks(1L, List.of(201L));
        verify(points, never()).deleteChapterLinks(any(), any());
    }

    @Test
    void refusesUnknownOrForeignChapterWithoutEditingAnyChapter() {
        KbKp request = point();
        request.setOutlineIds(List.of(10L, 20L));
        request.setChapterBindings(List.of(new KbKpChapterBindingPatch(10L, List.of()),
                new KbKpChapterBindingPatch(20L, List.of(101L))));
        when(points.selectOutlineIds(1L)).thenReturn(List.of(10L, 20L));
        when(points.selectOutlineBindings(1L)).thenReturn(List.of(binding(10L, 101L)));
        when(points.selectChapterNodes(List.of(101L))).thenReturn(List.of(node(10L, 101L)));

        assertEquals(400, assertThrows(ServiceException.class, () -> service.update(request)).getCode());
        verify(points, never()).update(any());
        verify(points, never()).deleteChapterLinks(any(), any());
        verify(points, never()).insertChapterLinks(any(), any());
    }

    @Test
    void emptyPatchListDoesNotImplicitlyClearLinksToDroppedOutline() {
        KbKp request = point();
        request.setOutlineIds(List.of(20L));
        request.setChapterBindings(List.of());
        when(points.selectOutlineIds(1L)).thenReturn(List.of(10L, 20L));
        when(points.countChapterLinks(1L, 10L)).thenReturn(1L);

        assertEquals(409, assertThrows(ServiceException.class, () -> service.update(request)).getCode());
        verify(points, never()).deleteChapterLinks(any(), any());
        verify(points, never()).deleteOutline(any(), any());
    }

    @Test
    void rejectsChapterEditFromStalePointBeforeAnyWrite() {
        KbKp request = point();
        request.setRowVersion(4L);
        request.setOutlineIds(List.of(10L));
        request.setChapterBindings(List.of(new KbKpChapterBindingPatch(10L, List.of(101L))));

        assertEquals(409, assertThrows(ServiceException.class, () -> service.update(request)).getCode());
        verify(points, never()).update(any());
        verify(points, never()).deleteChapterLinks(any(), any());
        verify(points, never()).insertChapterLinks(any(), any());
    }

    @Test
    void chapterEditorBumpsOnlyPointsWhoseBindingChanged() {
        KbOutlineNodeMapper nodes = mock(KbOutlineNodeMapper.class);
        KbOutlineServiceImpl chapterService =
                new KbOutlineServiceImpl(outlines, nodes, points, mock(KnowledgeDictionary.class));
        KbOutlineNode request = node(10L, 101L);
        request.setKpIds(List.of(2L, 3L));
        request.setUpdateBy("chapter-tester");
        when(nodes.lockById(101L)).thenReturn(node(10L, 101L));
        when(nodes.selectById(101L)).thenReturn(node(10L, 101L));
        when(nodes.selectKpIds(101L)).thenReturn(List.of(1L, 2L));
        when(nodes.update(request)).thenReturn(1);
        when(outlines.selectById(10L)).thenReturn(textbook(10L));
        when(points.lockById(3L)).thenReturn(point());

        chapterService.updateNode(request);

        InOrder order = inOrder(points, nodes);
        order.verify(points).lockGraph();
        order.verify(nodes).lockById(101L);
        order.verify(nodes).deleteKpLinks(101L, List.of(1L));
        order.verify(nodes).insertKp(101L, 3L);
        order.verify(points).touchRelations(List.of(1L, 3L), "chapter-tester");
    }

    @Test
    void chapterEditorRejectsStaleVersionAfterPointSideMove() {
        KbOutlineNodeMapper nodes = mock(KbOutlineNodeMapper.class);
        KbOutlineServiceImpl chapterService =
                new KbOutlineServiceImpl(outlines, nodes, points, mock(KnowledgeDictionary.class));
        KbOutlineNode stale = node(10L, 101L);
        stale.setRowVersion(1L);
        when(nodes.lockById(101L)).thenReturn(node(10L, 101L));

        assertEquals(409, assertThrows(ServiceException.class, () -> chapterService.updateNode(stale)).getCode());
        verify(nodes, never()).update(any());
        verify(points, never()).touchRelations(any(), any());
    }

    private KbKp point() {
        KbKp point = new KbKp();
        point.setId(1L);
        point.setRowVersion(5L);
        point.setName("乘法分配律");
        point.setSubject("MATH");
        point.setUpdateBy("chapter-tester");
        return point;
    }

    private KbOutline textbook(long id) {
        KbOutline outline = new KbOutline();
        outline.setId(id);
        outline.setSubject("MATH");
        outline.setCatalogKind("TEXTBOOK");
        return outline;
    }

    private KbOutlineNode node(long outlineId, long nodeId) {
        KbOutlineNode node = new KbOutlineNode();
        node.setId(nodeId);
        node.setOutlineId(outlineId);
        node.setTitle("章节 " + nodeId);
        node.setSortOrder(0);
        node.setRowVersion(2L);
        return node;
    }

    private KbKpOutlineBinding binding(long outlineId, long nodeId) {
        KbKpOutlineBinding binding = new KbKpOutlineBinding();
        binding.setOutlineId(outlineId);
        binding.setNodeId(nodeId);
        return binding;
    }
}
