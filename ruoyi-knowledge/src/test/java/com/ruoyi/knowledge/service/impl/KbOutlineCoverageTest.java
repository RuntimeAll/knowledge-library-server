package com.ruoyi.knowledge.service.impl;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.domain.KbKp;
import com.ruoyi.knowledge.domain.KbOutline;
import com.ruoyi.knowledge.domain.KbOutlineNode;
import com.ruoyi.knowledge.domain.dto.KbOutlineCoverageUpdate;
import com.ruoyi.knowledge.mapper.KbKpMapper;
import com.ruoyi.knowledge.mapper.KbOutlineMapper;
import com.ruoyi.knowledge.mapper.KbOutlineNodeMapper;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class KbOutlineCoverageTest {
    private final KbOutlineMapper outlines = mock(KbOutlineMapper.class);
    private final KbOutlineNodeMapper chapters = mock(KbOutlineNodeMapper.class);
    private final KbKpMapper points = mock(KbKpMapper.class);
    private final KnowledgeDictionary dictionary = mock(KnowledgeDictionary.class);
    private final KbOutlineServiceImpl service = new KbOutlineServiceImpl(outlines, chapters, points, dictionary);

    @Test
    void listProjectsEmptyWithoutLosingPageIdentity() {
        var empty = branch();
        empty.setNodeCount(0L);
        var partial = branch();
        partial.setNodeCount(5L);
        partial.setPendingKpCount(2L);
        partial.setCoverageStatus("PARTIAL");
        var page = new ArrayList<>(List.of(empty, partial));
        var query = new KbOutline();
        when(outlines.selectList(query)).thenReturn(page);

        assertSame(page, service.list(query));
        assertEquals("EMPTY", empty.getCoverageStatus());
        assertEquals("PARTIAL", partial.getCoverageStatus());
        assertEquals(2L, partial.getPendingKpCount());
        verifyNoInteractions(chapters);
        query.setCoverageStatus("WRONG");
        assertEquals(400, assertThrows(ServiceException.class, () -> service.list(query)).getCode());
    }

    @Test
    void updatesOnlyCoverageAndLeavesOutlineVersionUntouched() {
        var stored = branch();
        when(outlines.lockById(41L)).thenReturn(stored);
        when(outlines.selectById(41L)).thenReturn(stored);
        when(outlines.countNodes(41L)).thenReturn(1L);
        when(outlines.updateCoverage(stored)).thenReturn(1);
        when(chapters.selectList(any())).thenReturn(List.of(chapter()));

        KbOutline result = service.updateCoverage(
                new KbOutlineCoverageUpdate(41L, 2L, 3L, "COMPLETE", "  已按原目录逐条核对  "), "admin-test");
        assertEquals(2L, result.getRowVersion());
        assertEquals("COMPLETE", result.getCoverageStatus());
        assertEquals("已按原目录逐条核对", result.getCoverageNote());
        assertEquals(1L, result.getNodeCount());
        verify(outlines).updateCoverage(stored);
        verify(outlines, never()).update(any());
    }

    @Test
    void enforcesEvidenceAndBothVersions() {
        var stored = branch();
        when(outlines.lockById(41L)).thenReturn(stored);

        assertEquals(409, assertThrows(ServiceException.class, () -> claim(1L, 3L, "COMPLETE", "已核全册")).getCode());
        assertEquals(409, assertThrows(ServiceException.class, () -> claim(2L, 2L, "COMPLETE", "已核全册")).getCode());
        assertEquals(400, assertThrows(ServiceException.class, () -> claim(2L, 3L, "EMPTY", "")).getCode());
        assertEquals(400, assertThrows(ServiceException.class, () -> claim(2L, 3L, "COMPLETE", "已核全册")).getCode());
        when(outlines.countNodes(41L)).thenReturn(1L);
        assertEquals(400, assertThrows(ServiceException.class, () -> claim(2L, 3L, "PARTIAL", " ")).getCode());
        stored.setStatus("DRAFT");
        assertEquals(400, assertThrows(ServiceException.class, () -> claim(2L, 3L, "COMPLETE", "已核全册")).getCode());
        stored.setStatus("CONFIRMED");
        stored.setCatalogSource(null);
        assertEquals(400, assertThrows(ServiceException.class, () -> claim(2L, 3L, "COMPLETE", "已核全册")).getCode());
        verify(outlines, never()).updateCoverage(any());
    }

    @Test
    void normalUpdatePreservesCoverageUnlessEvidenceChanges() {
        var stored = branch();
        stored.setCoverageStatus("COMPLETE");
        stored.setCoverageNote("全册目录已核");
        when(outlines.lockById(41L)).thenReturn(stored);
        when(outlines.selectById(41L)).thenReturn(stored);
        when(outlines.countNodes(41L)).thenReturn(1L);
        when(outlines.update(any())).thenReturn(1);
        when(chapters.selectList(any())).thenReturn(List.of(chapter()));

        var input = branch();
        input.setCoverageStatus("EMPTY");
        input.setCoverageNote(null);
        service.update(input);
        assertEquals("COMPLETE", input.getCoverageStatus());
        assertEquals("全册目录已核", input.getCoverageNote());
        assertEquals(3L, input.getCoverageVersion());

        input = branch();
        input.setEdition("2026");
        service.update(input);
        assertEquals("DRAFT", input.getStatus());
        assertEquals("UNASSESSED", input.getCoverageStatus());
        assertEquals(4L, input.getCoverageVersion());
        assertTrue(input.getCoverageNote().contains("待重新核对"));
    }

    @Test
    void completingVerificationWritesOnlyTextbookEvidenceAndStatus() {
        var stored = branch();
        stored.setStatus("DRAFT");
        stored.setEdition(null);
        when(outlines.lockById(41L)).thenReturn(stored);
        when(outlines.countNodes(41L)).thenReturn(1L);
        when(outlines.completeVerification(any())).thenReturn(1);
        when(outlines.selectById(41L)).thenReturn(stored);
        when(chapters.selectList(any())).thenReturn(List.of(chapter()));

        var input = branch();
        input.setCatalogSource("电子课本网新版目录");
        input.setEdition("2025版");
        service.update(input);

        verify(outlines).completeVerification(input);
        verify(outlines, never()).update(any());
        verify(outlines, never()).countCatalogReferences(any());
        verify(chapters, never()).update(any());
        verify(points, never()).insertOutline(any(), any());
    }

    @Test
    void appendingAChapterInvalidatesPriorCompleteClaim() {
        var stored = branch();
        stored.setCoverageStatus("COMPLETE");
        when(outlines.lockById(41L)).thenReturn(stored);
        when(outlines.update(stored)).thenReturn(1);
        var input = chapter();
        when(chapters.selectById(input.getId())).thenReturn(input);

        service.createNode(input);
        assertEquals("DRAFT", stored.getStatus());
        assertEquals("UNASSESSED", stored.getCoverageStatus());
        assertEquals(4L, stored.getCoverageVersion());
        verify(outlines).update(stored);
    }

    @Test
    void pendingChapterFilterRequiresAnOutline() {
        var query = new KbKp();
        query.setMissingChapter(true);
        var kpService = new KbKpServiceImpl(points, outlines, dictionary);

        assertEquals(400, assertThrows(ServiceException.class, () -> kpService.list(query)).getCode());
        verifyNoInteractions(points);
    }

    @Test
    void queryPlansKeepPendingCountsAndFiltersScopedToTheCurrentBook() throws IOException {
        var config = new Configuration();
        for (String mapper : List.of("KbOutlineMapper", "KbKpMapper")) {
            String resource = "mapper/knowledge/" + mapper + ".xml";
            try (var input = getClass().getClassLoader().getResourceAsStream(resource)) {
                assertNotNull(input);
                new XMLMapperBuilder(input, config, resource, config.getSqlFragments()).parse();
            }
        }
        var outlineQuery = new KbOutline();
        outlineQuery.setCoverageStatus("EMPTY");
        String emptySql = sql(config, "KbOutlineMapper", outlineQuery);
        assertTrue(emptySql.contains("AS node_count"));
        assertTrue(emptySql.contains("AS pending_kp_count"));
        assertTrue(emptySql.contains("n.outline_id=b.outline_id"));
        assertTrue(emptySql.contains("NOT EXISTS (SELECT 1 FROM kb_outline_node n WHERE n.outline_id=o.id)"));
        outlineQuery.setCoverageStatus("PARTIAL");
        assertTrue(sql(config, "KbOutlineMapper", outlineQuery).contains("o.coverage_status=?"));

        var kpQuery = new KbKp();
        kpQuery.setOutlineId(41L);
        kpQuery.setMissingChapter(true);
        String kpSql = sql(config, "KbKpMapper", kpQuery);
        assertTrue(kpSql.contains("b.outline_id=?"));
        assertTrue(kpSql.contains("m.kp_id=k.id AND n.outline_id=?"));
    }

    private void claim(long rowVersion, long coverageVersion, String status, String note) {
        service.updateCoverage(new KbOutlineCoverageUpdate(41L, rowVersion, coverageVersion, status, note), "admin-test");
    }

    private static String sql(Configuration config, String mapper, Object query) {
        return config.getMappedStatement("com.ruoyi.knowledge.mapper." + mapper + ".selectList")
                .getBoundSql(query).getSql().replaceAll("\s+", " ").trim();
    }

    private static KbOutline branch() {
        var row = new KbOutline();
        row.setId(41L);
        row.setTitle("七年级上册");
        row.setRowVersion(2L);
        row.setCoverageVersion(3L);
        row.setCoverageStatus("UNASSESSED");
        row.setCatalogKind("TEXTBOOK");
        row.setSubject("MATH");
        row.setTextbookVersion("RENJIAO");
        row.setGrade("G7");
        row.setTerm("FIRST");
        row.setEdition("2024");
        row.setCatalogSource("教材版权页和目录");
        row.setStatus("CONFIRMED");
        return row;
    }

    private static KbOutlineNode chapter() {
        var row = new KbOutlineNode();
        row.setId(20L);
        row.setOutlineId(41L);
        row.setTitle("第一章");
        return row;
    }
}
