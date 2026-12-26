package com.ruoyi.knowledge.search;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.search.MethodScope.Node;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class MethodScopeTest {
    private static final List<Node> NODES = List.of(new Node(35,0,1), new Node(91,35,2),
            new Node(2,0,2), new Node(51,2,1), new Node(25,2,2), new Node(7,25,1),
            new Node(3,2,2), new Node(1,2,3), new Node(8,0,4));

    @Test void subtreeAndLearnedFrontierAreOrderedBySiblingsNotIds() {
        assertEquals(Set.of(25L,7L), MethodScope.chapters(NODES,25,false));
        assertEquals(Set.of(35L,91L,51L,25L,7L), MethodScope.chapters(NODES,25,true));
        assertEquals(Set.of(2L,51L,25L,7L,3L,1L), MethodScope.chapters(NODES,2,false));
        assertThrows(ServiceException.class, () -> MethodScope.chapters(NODES,42,false));
        assertThrows(ServiceException.class, () -> MethodScope.chapters(List.of(new Node(2,7,1)),2,true));
        var cycle=List.of(new Node(2,7,1),new Node(7,2,0));
        assertThrows(ServiceException.class, () -> MethodScope.chapters(cycle,2,false));
    }

    @Test void noUnboundedOrUnknownScope() {
        for (var options : List.of(Map.of("grade","G10"),Map.of("term","summer"),Map.of("scope","ALL"),
                Map.of("chapterNodeId","8"),Map.of("edition","2026"),Map.of("outlineId","0"),
                Map.of("scope","LEARNED","grade","G7"),Map.of("scope","LEARNED","textbookVersion","人教版"))) {
            assertThrows(ServiceException.class, () -> MethodScope.parse(options));
        }
        var service = new MethodDirectory(new JdbcTemplate());
        assertThrows(ServiceException.class, () -> service.lookup("MATH", null, false));
        assertThrows(ServiceException.class, () -> service.lookup("MATH", "比较", true,
                MethodScope.parse(Map.of("grade","G4"))));
    }

    @Test void separateExactAndCumulativeRanges() {
        var current = MethodScope.parse(Map.of("grade","G4","term","SECOND","textbookVersion","人教版"))
                .select(new JdbcTemplate(),"MATH");
        assertEquals(List.of("G4","SECOND","RENJIAO","MATH"),current.args());
        assertFalse(current.sql().contains("o.grade<?"));
        var learned = MethodScope.parse(Map.of("scope","LEARNED","grade","G4","textbookVersion","人教版","term","SECOND"))
                .select(new JdbcTemplate(),"MATH");
        assertEquals(List.of("G4","SECOND","G4","G4","RENJIAO","MATH"),learned.args());
        assertTrue(learned.sql().contains("o.term='FIRST'"));
        var first = MethodScope.parse(Map.of("scope","LEARNED","grade","G4","textbookVersion","人教版","term","FIRST"))
                .select(new JdbcTemplate(),"MATH");
        assertFalse(first.sql().contains("o.term='FIRST'"));
    }

    @Test void explicitOlympiadExceptionAndUnrelatedSearchDoNotLoadMethods() {
        Map<String,Object> filters = Map.of("subject","MATH","methodCode","MATH_DIFF","outlineId",35);
        var request = FindRequest.parse(Map.of("text","MATH_DIFF","filters",filters));
        var scope = request.methodScope(FindIntent.parse(request,null));
        assertEquals(35L,scope.book());
        assertTrue(scope.learned());
        var unrelated=FindRequest.parse(Map.of("text","求平均数", "filters",Map.of("outlineId",35)));
        assertNull(unrelated.methodScope(FindIntent.parse(unrelated,null)));
        var olympiad = FindRequest.parse(Map.of("text","MATH_DIFF","filters",
                Map.of("methodCode","MATH_DIFF","outlineId",35,"olympiad",true)));
        assertNull(olympiad.methodScope(FindIntent.parse(olympiad,null)));
        assertThrows(ServiceException.class, () -> FindRequest.parse(Map.of("text","求平均数",
                "filters",Map.of("olympiad","true"))));
    }

    static <T> T mapRow(RowMapper<T> mapper, Object... fields) {
        try {
            ResultSet row=mock(ResultSet.class);
            for (int i=0;i<fields.length;i++) {
                Object value=fields[i];
                if (value instanceof Integer n) { when(row.getInt(i+1)).thenReturn(n); }
                else if (value instanceof Long n) { when(row.getLong(i+1)).thenReturn(n); }
                else { when(row.getString(i+1)).thenReturn((String)value); }
            }
            return mapper.mapRow(row,0);
        } catch (SQLException e) { throw new AssertionError(e); }
    }

    private static class Queries extends JdbcTemplate {
        private final List<String> queries=new ArrayList<>();
        private final List<List<Object>> parameters=new ArrayList<>();
        int positionVersion=4;

        @Override public <T> List<T> query(String sql, RowMapper<T> mapper, Object... args) {
            assertEquals(sql.chars().filter(ch->ch=='?').count(),args.length);
            queries.add(sql);
            parameters.add(Arrays.asList(args));
            if (sql.contains("FROM kb_outline WHERE") || sql.contains("FROM kb_outline\n")) {
                return List.of(mapRow(mapper,"MATH","RENJIAO","G4","SECOND"));
            }
            if (sql.contains("FROM kb_outline_node WHERE")) {
                return NODES.stream().map(n->mapRow(mapper,n.id(),n.parent(),n.order())).toList();
            }
            if (sql.contains("SELECT m.id,m.method_code")) {
                return List.of(mapRow(mapper,"21","MEAN","MATH",null,"ACTIVE",4,"VERIFIED",
                        "求平均数","等权","先求和",null,null));
            }
            if (sql.contains("SELECT b.method_id,b.definition_version")) {
                return List.of(mapRow(mapper,"21",positionVersion,"33","25","四下","均值","MATH","RENJIAO","G4","SECOND","2025"));
            }
            throw new AssertionError(sql);
        }
    }

    @Test void validateBookAndChapterAndPreserveStringIds() {
        var db=new Queries();
        var service=new MethodDirectory(db);
        var scope=MethodScope.parse(Map.of("outlineId","33","chapterNodeId","25","scope","LEARNED"));
        var result=service.lookup("MATH",null,false,scope);
        assertEquals(4,db.queries.size());
        assertEquals("33",result.get(0).outlineBindings().get(0).outlineId());
        assertEquals("25",result.get(0).outlineBindings().get(0).nodeId());
        String sql=db.queries.get(2);
        assertTrue(sql.indexOf("EXISTS (SELECT 1 FROM kb_method_outline_node") < sql.indexOf("LIMIT 100"));
        assertTrue(sql.contains("n.row_version=b.node_version") && sql.contains("o.row_version=b.outline_version"));
        assertTrue(sql.contains("k.row_version=b.kp_version") && sql.contains("k.subject=o.subject"));
        assertTrue(sql.contains("b.definition_version=d.definition_version") && sql.contains("o.subject=m.subject"));
        assertTrue(sql.contains("o.status='CONFIRMED'") && sql.contains("o.catalog_kind='TEXTBOOK'"));
        assertEquals(false,db.parameters.get(2).get(1));
        assertTrue(db.parameters.get(2).containsAll(List.of(25L,7L,35L,91L,51L)));
        assertFalse(db.parameters.get(2).contains(1L));
        assertThrows(ServiceException.class,()->service.lookup("SCIENCE",null,false,scope));
        assertThrows(ServiceException.class,()->service.lookup("MATH",null,false,
                MethodScope.parse(Map.of("outlineId","33","grade","G7"))));
        assertThrows(ServiceException.class,()->service.lookup("MATH",null,false,
                MethodScope.parse(Map.of("outlineId","33","chapterNodeId","999"))));
    }

    @Test void keywordCompatibleButPreviousVersionCannotSatisfyScope() {
        var db=new Queries();
        var service=new MethodDirectory(db);
        db.positionVersion=2;
        var scope=MethodScope.parse(Map.of("grade","G4"));
        assertTrue(service.lookup("MATH","求平均数",false,scope).isEmpty());
        assertTrue(db.queries.get(0).contains("kb_method_alias"));
        var methods=service.lookup("MATH","求平均数",false);
        assertTrue(methods.get(0).outlineBindings().isEmpty());
        assertTrue(db.queries.get(2).contains("LIMIT 20"));
    }
}
