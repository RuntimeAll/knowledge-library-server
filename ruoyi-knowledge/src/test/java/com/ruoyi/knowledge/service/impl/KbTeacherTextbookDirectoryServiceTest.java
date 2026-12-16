package com.ruoyi.knowledge.service.impl;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.domain.KbOutline;
import com.ruoyi.knowledge.domain.KbOutlineNode;
import com.ruoyi.knowledge.dto.KbTeacherTextbookDirectory;
import com.ruoyi.knowledge.dto.KbTeacherTextbookDirectory.Resolution;
import com.ruoyi.knowledge.dto.KbTeacherTextbookDirectory.UnavailableReason;
import com.ruoyi.knowledge.mapper.KbOutlineMapper;
import com.ruoyi.knowledge.mapper.KbOutlineNodeMapper;

import java.util.List;
import java.util.Map;

import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.ParameterMapping;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class KbTeacherTextbookDirectoryServiceTest {
    private final KbOutlineMapper outlines = mock(KbOutlineMapper.class);
    private final KbOutlineNodeMapper chapters = mock(KbOutlineNodeMapper.class);
    private final KbTeacherTextbookDirectoryService service = new KbTeacherTextbookDirectoryService(outlines, chapters);

    @Test
    void readsOnlyTheSelectedBookAndPreservesParentIdsAndIntegerPrecision() {
        when(outlines.selectConfirmedTeacherDirectory(any())).thenReturn(List.of(book(16L)));
        when(chapters.selectTeacherDirectoryNodes(16L))
                .thenReturn(List.of(chapter(27L, null, 1), chapter(31L, 27L, 2),
                        chapter(9007199254740993L, 31L, 3)));

        var result = service.get(" MATH ", " JUNIOR ", "浙教版", " G7 ", " FIRST ", null);

        assertEquals(Resolution.MATCHED, result.resolution());
        assertEquals(new KbTeacherTextbookDirectory.Outline("16", "确认教材 16", "核对版次 16", "ZHEJIAO"), result.outline());
        assertEquals(List.of(
                new KbTeacherTextbookDirectory.Node("27", null, "章节 27", 1),
                new KbTeacherTextbookDirectory.Node("31", "27", "章节 31", 2),
                new KbTeacherTextbookDirectory.Node("9007199254740993", "31", "章节 9007199254740993", 3)),
                result.nodes());
        var query = ArgumentCaptor.forClass(KbOutline.class);
        verify(outlines).selectConfirmedTeacherDirectory(query.capture());
        assertEquals(List.of("MATH", "ZHEJIAO", "G7", "FIRST"), List.of(
                query.getValue().getSubject(), query.getValue().getTextbookVersion(),
                query.getValue().getGrade(), query.getValue().getTerm()));
        verify(chapters).selectTeacherDirectoryNodes(16L);
        verifyNoMoreInteractions(outlines, chapters);
    }

    @Test
    void anEmptyChapterIsStillTeacherNavigation() {
        when(outlines.selectConfirmedTeacherDirectory(any())).thenReturn(List.of(book(27L)));
        when(chapters.selectTeacherDirectoryNodes(27L)).thenReturn(List.of(chapter(353L, null, 5)));

        var result = service.get("MATH", "JUNIOR", "ZHEJIAO", "G8", "FIRST", null);

        assertEquals(Resolution.MATCHED, result.resolution());
        assertEquals(List.of(new KbTeacherTextbookDirectory.Node("353", null, "章节 353", 5)), result.nodes());
        verify(chapters).selectTeacherDirectoryNodes(27L);
        verifyNoMoreInteractions(chapters);
    }

    @Test
    void draftOnlyAndEmptyScopesAdvertiseNoPrivateBookInformation() {
        when(outlines.existsDraftTeacherDirectory(any())).thenReturn(true, false);

        var pending = service.get("MATH", "PRIMARY", null, "G2", "FIRST", null);
        assertEquals(Resolution.NOT_FOUND, pending.resolution());
        assertEquals(UnavailableReason.NO_CONFIRMED_TEXTBOOK, pending.reason());
        assertNull(pending.outline());
        assertTrue(pending.candidates().isEmpty() && pending.nodes().isEmpty());

        var absent = service.get("MATH", "PRIMARY", "RENJIAO", "G2", "FIRST", null);
        assertEquals(UnavailableReason.NO_TEXTBOOK, absent.reason());
        assertNull(absent.outline());
        verifyNoInteractions(chapters);
    }

    @Test
    void allConfirmedCandidatesAreReturnedWithoutNodeLookups() {
        var otherPublisher = book(18L);
        otherPublisher.setTextbookVersion("RENJIAO");
        when(outlines.selectConfirmedTeacherDirectory(any())).thenReturn(List.of(book(16L), book(17L), otherPublisher));

        var result = service.get("MATH", "JUNIOR", null, "G7", "FIRST", null);

        assertEquals(Resolution.AMBIGUOUS, result.resolution());
        assertNull(result.outline());
        assertNull(result.reason());
        assertTrue(result.nodes().isEmpty());
        assertEquals(List.of("16", "17", "18"), result.candidates().stream()
                .map(KbTeacherTextbookDirectory.Outline::id).toList());
        assertEquals("核对版次 16", result.candidates().get(0).edition());
        assertEquals("RENJIAO", result.candidates().get(2).textbookVersion());
        verify(outlines, never()).existsDraftTeacherDirectory(any());
        verifyNoInteractions(chapters);
    }

    @Test
    void explicitSelectionKeepsScopeAndReturnsOnlyThatBook() {
        long id = 9007199254740993L;
        when(outlines.selectConfirmedTeacherDirectory(any())).thenReturn(List.of(book(id)));
        var result = service.get("MATH", "JUNIOR", "浙教版", "G7", "FIRST", Long.toString(id));

        assertEquals(Resolution.MATCHED, result.resolution());
        assertEquals(Long.toString(id), result.outline().id());
        assertTrue(result.candidates().isEmpty());
        var query = ArgumentCaptor.forClass(KbOutline.class);
        verify(outlines).selectConfirmedTeacherDirectory(query.capture());
        assertEquals(id, query.getValue().getId());
        assertEquals(List.of("MATH", "ZHEJIAO", "G7", "FIRST"), List.of(query.getValue().getSubject(),
                query.getValue().getTextbookVersion(), query.getValue().getGrade(), query.getValue().getTerm()));
        verify(chapters).selectTeacherDirectoryNodes(id);
        verifyNoMoreInteractions(outlines, chapters);
    }

    @Test
    void inaccessibleExplicitIdDoesNotProbeDraftsOrReadNodes() {
        var result = service.get("MATH", "PRIMARY", "RENJIAO", "G2", "FIRST", "25");
        assertEquals(Resolution.NOT_FOUND, result.resolution());
        assertEquals(UnavailableReason.OUTLINE_UNAVAILABLE, result.reason());
        assertNull(result.outline());
        assertTrue(result.candidates().isEmpty() && result.nodes().isEmpty());
        verify(outlines, never()).existsDraftTeacherDirectory(any());
        verifyNoInteractions(chapters);
    }

    @Test
    void rejectsInvalidInputsAndKeepsInconsistentStageOutOfTheDatabase() {
        for (String id : List.of("", "0", "01", "-1", "9223372036854775808")) {
            assertEquals(400, assertThrows(ServiceException.class,
                    () -> service.get("MATH", "JUNIOR", "ZHEJIAO", "G7", "FIRST", id)).getCode());
        }
        assertEquals(400, assertThrows(ServiceException.class,
                () -> service.get("MATH", "JUNIOR", "ZHEJIAO", "G10", "FIRST", null)).getCode());
        assertEquals(400, assertThrows(ServiceException.class,
                () -> service.get("MATH", "ALL", "ZHEJIAO", "G7", "FIRST", null)).getCode());
        assertEquals(400, assertThrows(ServiceException.class,
                () -> service.get("MATH", "JUNIOR", " ", "G7", "FIRST", null)).getCode());
        var mismatch = service.get("MATH", "PRIMARY", "ZHEJIAO", "G7", "FIRST", null);
        assertEquals(UnavailableReason.NO_TEXTBOOK, mismatch.reason());
        verifyNoInteractions(outlines, chapters);
    }

    @Test
    void mapperEnforcesConfirmedScopeAndProjectsOnlyNavigationFields() throws Exception {
        var configuration = new Configuration();
        for (String name : List.of("KbOutlineMapper", "KbOutlineNodeMapper")) {
            String resource = "mapper/knowledge/" + name + ".xml";
            try (var input = getClass().getClassLoader().getResourceAsStream(resource)) {
                assertNotNull(input);
                new XMLMapperBuilder(input, configuration, resource, configuration.getSqlFragments()).parse();
            }
        }

        var scope = new KbOutline();
        scope.setId(16L);
        scope.setTextbookVersion("ZHEJIAO");
        BoundSql selected = configuration.getMappedStatement(
                KbOutlineMapper.class.getName() + ".selectConfirmedTeacherDirectory").getBoundSql(scope);
        assertEquals("SELECT id, title, textbook_version, edition FROM kb_outline "
                + "WHERE catalog_kind='TEXTBOOK' AND subject=? AND grade=? AND term=? "
                + "AND CASE textbook_version WHEN '浙教版' THEN 'ZHEJIAO' WHEN '人教版' THEN 'RENJIAO' "
                + "ELSE textbook_version END = ? AND status='CONFIRMED' AND id=? ORDER BY id", sql(selected));
        assertEquals(List.of("subject", "grade", "term", "textbookVersion", "id"),
                selected.getParameterMappings().stream().map(ParameterMapping::getProperty).toList());

        BoundSql unscopedVersion = configuration.getMappedStatement(
                KbOutlineMapper.class.getName() + ".selectConfirmedTeacherDirectory").getBoundSql(new KbOutline());
        assertFalse(sql(unscopedVersion).contains("CASE"));
        assertFalse(sql(unscopedVersion).contains("LIMIT"));
        BoundSql drafts = configuration.getMappedStatement(
                KbOutlineMapper.class.getName() + ".existsDraftTeacherDirectory").getBoundSql(scope);
        assertTrue(sql(drafts).startsWith("SELECT EXISTS (SELECT 1 FROM kb_outline"));
        assertTrue(sql(drafts).contains("status='DRAFT'"));
        assertEquals(List.of("subject", "grade", "term", "textbookVersion"),
                drafts.getParameterMappings().stream().map(ParameterMapping::getProperty).toList());

        BoundSql chaptersSql = configuration.getMappedStatement(
                KbOutlineNodeMapper.class.getName() + ".selectTeacherDirectoryNodes").getBoundSql(Map.of("outlineId", 16L));
        assertEquals("SELECT node.id, parent.id AS parent_id, node.title, COALESCE(node.sort_order, 0) AS sort_order "
                + "FROM kb_outline_node node LEFT JOIN kb_outline_node parent ON parent.id=node.parent_id "
                + "AND parent.outline_id=node.outline_id WHERE node.outline_id=? ORDER BY sort_order,node.id", sql(chaptersSql));
        assertEquals(List.of("outlineId"), chaptersSql.getParameterMappings().stream()
                .map(ParameterMapping::getProperty).toList());
    }

    private static String sql(BoundSql bound) {
        return bound.getSql().replaceAll("\\s+", " ").trim();
    }

    private static KbOutline book(long id) {
        var book = new KbOutline();
        book.setId(id);
        book.setTitle("确认教材 " + id);
        book.setTextbookVersion("浙教版");
        book.setEdition("核对版次 " + id);
        return book;
    }

    private static KbOutlineNode chapter(long id, Long parentId, int sortOrder) {
        var node = new KbOutlineNode();
        node.setId(id);
        node.setParentId(parentId);
        node.setTitle("章节 " + id);
        node.setSortOrder(sortOrder);
        return node;
    }
}
