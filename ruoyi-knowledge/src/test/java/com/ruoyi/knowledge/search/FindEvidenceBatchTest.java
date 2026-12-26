package com.ruoyi.knowledge.search;

import com.ruoyi.knowledge.domain.KbQuestion;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.test.util.ReflectionTestUtils;

import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

class FindEvidenceBatchTest {
    private static final class Queries extends JdbcTemplate {
        final List<Map<String,Object>> points = new ArrayList<>();
        final List<Map<String,Object>> solutions = new ArrayList<>();
        final List<List<Object>> parameters = new ArrayList<>();
        @Override public <T> List<T> query(String sql, RowMapper<T> mapper, Object... args) {
            parameters.add(Arrays.asList(args));
            if (sql.contains("FROM kb_outline\n")) {
                return List.of(MethodScopeTest.mapRow(mapper, "MATH","RENJIAO","G4","FIRST"));
            }
            assertTrue(sql.contains("kb_method_outline_node") && sql.contains("nx.definition_version>d.definition_version"));
            assertTrue(sql.contains("d.review_status='VERIFIED'") && sql.contains("b.definition_version=d.definition_version"));
            assertEquals(args.length,sql.chars().filter(c -> c=='?').count());
            return List.of(MethodScopeTest.mapRow(mapper, "10",3),MethodScopeTest.mapRow(mapper, "12",3));
        }
        @Override public List<Map<String,Object>> queryForList(String query, Object... args) {
            parameters.add(Arrays.asList(args));
            if (query.contains("kb_question_part_kp")) { return points; }
            assertTrue(query.contains("PARTITION BY revision_id,part_key,solution_key"));
            assertTrue(query.contains("ORDER BY solution_version DESC"));
            assertTrue(query.contains("s.rn=1"));
            return solutions;
        }
    }

    private final Queries db = new Queries();
    private final FindEvidence evidence = new FindEvidence(mock(DataSource.class));

    FindEvidenceBatchTest() {
        ReflectionTestUtils.setField(evidence, "db", db);
    }

    private static KbQuestion question(Long revision, String subject) {
        KbQuestion q = new KbQuestion();
        q.setSubject(subject);
        q.setContentRevisionId(revision);
        return q;
    }

    private Map<String,Object> row(long revision, String part, long id, String subject, String status) {
        var row = new HashMap<String,Object>();
        row.put("revision_id", revision);
        row.put("part_key", part);
        row.put("id", id);
        row.put("solution_key", "common");
        row.put("solution_version", 7);
        row.put("review_status", status);
        row.put("steps_json", "[]");
        row.put("method_id", id);
        row.put("method_subject", subject);
        row.put("method_code", "M"+id);
        row.put("name", "方法"+id);
        row.put("definition_version", 3);
        row.put("step_ref", "S1");
        row.put("role", "MAIN");
        db.solutions.add(row);
        return row;
    }

    @Test void wholeSolutionMustFitIncludingAuxiliaryAndDependencies() {
        row(1,"A",10,"MATH","VERIFIED");
        var aux=row(1,"A",10,"MATH","VERIFIED");
        aux.put("role","AUX");
        aux.put("method_id",11L);
        row(1,"A",12,"MATH","VERIFIED").put("solution_key","second");
        row(1,"B",13,"MATH","VERIFIED");
        var scope=MethodScope.parse(Map.of("outlineId","35","scope","LEARNED"));
        var batch=evidence.batch(List.of(question(1L,"MATH")),scope,"MATH");
        var paths=batch.read(1L,"A","MATH",null,List.of()).paths();
        assertEquals(1,paths.size());
        assertEquals("second",paths.get(0).summary().solutionKey());
        assertTrue(batch.read(1L,"A","MATH",null,List.of("B")).paths().isEmpty());
        assertEquals(4,db.parameters.size());
        assertTrue(db.parameters.get(3).containsAll(List.of("10","11","12","13")));
        assertEquals(2,evidence.batch(List.of(question(1L,"MATH"))).read(1L,"A","MATH",null,List.of()).paths().size());
    }

    @Test void staleDefinitionDoesNotBorrowNewerApproval() {
        row(1,"",10,"MATH","VERIFIED").put("definition_version",2);
        var scope=MethodScope.parse(Map.of("outlineId","35","scope","LEARNED"));
        var batch=evidence.batch(List.of(question(1L,"MATH")),scope,"MATH");
        assertTrue(batch.read(1L,"","MATH",null,List.of()).paths().isEmpty());
    }

    @Test void noRevisionNoQueriesAndBoundedWindow() {
        var batch = evidence.batch(List.of(question(null,"MATH")));
        var facts = batch.read(null,"","MATH",List.of(9L),List.of());
        assertEquals(Set.of(9L), facts.points());
        assertFalse(facts.withdrawn());
        var questions = new ArrayList<KbQuestion>();
        for (long id = 1; id <= 33; id++) { questions.add(question(id,"MATH")); }
        assertThrows(IllegalArgumentException.class, () -> evidence.batch(questions));
        assertTrue(db.parameters.isEmpty());
        var full = evidence.batch(questions.subList(0,32));
        for (long id = 1; id <= 32; id++) { full.read(id,"A","MATH",null,List.of()); }
        assertEquals(2, db.parameters.size());
        assertEquals(32, db.parameters.get(0).size());
        assertEquals(db.parameters.get(0), db.parameters.get(1));
    }

    @Test void samePartAndSolutionKeysAcrossRevisionsPreserveOnlyExactEvidence() {
        db.points.add(Map.of("revision_id",1L,"part_key","A","subject","MATH","kp_id",4L));
        db.points.add(Map.of("revision_id",1L,"part_key","A","subject","SCIENCE","kp_id",5L));
        db.points.add(Map.of("revision_id",2L,"part_key","A","subject","SCIENCE","kp_id",6L));
        row(1,"A",10,"MATH","VERIFIED");
        var extra = row(1,"A",10,"MATH","VERIFIED");
        extra.put("role","AUX");
        extra.put("name","辅助法");
        extra.put("definition_version",1);
        row(1,"A",11,"MATH","VERIFIED").put("solution_key","other");
        row(1,"B",12,"MATH","CONFLICT");
        row(2,"A",13,"SCIENCE","VERIFIED").put("solution_version",2);
        var one = question(1L,"MATH");
        var batch = evidence.batch(List.of(one,question(2L,"SCIENCE"),one));
        var a = batch.read(1L,"A","MATH",List.of(9L),List.of());
        assertEquals(Set.of(4L), a.points());
        assertFalse(a.withdrawn());
        assertEquals(2, a.paths().size());
        var path = a.paths().get(0).summary();
        assertEquals(7, path.version());
        assertEquals(List.of("方法10","辅助法"), path.methods());
        assertEquals(1, path.methodEvidence().get(1).definitionVersion());
        assertEquals("other", a.paths().get(1).summary().solutionKey());
        var b = batch.read(2L,"A","SCIENCE",null,List.of());
        assertEquals(Set.of(6L), b.points());
        assertEquals(2, b.paths().get(0).summary().version());
        assertTrue(batch.read(2L,"A","MATH",null,List.of()).withdrawn());
        assertTrue(batch.read(1L,"A","MATH",null,List.of("B")).withdrawn());
        assertEquals(List.of(List.of(1L,2L),List.of(1L,2L)), db.parameters);
    }

    @Test void missingOrConflictedPrerequisitesAndIncompleteMethodsStayBlocked() {
        row(1,"A",21,"MATH","VERIFIED");
        row(1,"B",22,"MATH","VERIFIED");
        row(1,"C",23,"MATH","PENDING").put("evidence_ref","{\"gaps\":[\"CONFLICT\"]}");
        row(1,"D",24,"MATH","VERIFIED");
        row(1,"D",24,"SCIENCE","VERIFIED").put("role","AUX");
        row(1,"E",25,"MATH","WITHDRAWN");
        row(1,"F",26,"MATH","VERIFIED").remove("name");
        row(2,"Z",27,"MATH","VERIFIED");
        var batch = evidence.batch(List.of(question(1L,"MATH"),question(2L,"MATH")));
        var ok = batch.read(1L,"A","MATH",null,List.of("B","B"));
        assertFalse(ok.withdrawn());
        assertEquals(1, ok.paths().size());
        assertEquals(List.of("方法21"), ok.paths().get(0).summary().methods());
        for (var prior : List.of("C","D","E","F","Z")) {
            var blocked = batch.read(1L,"A","MATH",null,List.of(prior));
            assertTrue(blocked.withdrawn());
            assertTrue(blocked.paths().isEmpty());
        }
        assertTrue(batch.read(1L,"E","MATH",null,List.of()).withdrawn());
        assertEquals(2, db.parameters.size());
    }
}
