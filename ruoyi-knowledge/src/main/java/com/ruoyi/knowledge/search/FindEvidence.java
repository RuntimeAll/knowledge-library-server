package com.ruoyi.knowledge.search;

import com.ruoyi.knowledge.domain.KbQuestion;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Evidence is always tied to the immutable revision and one exact part. */
@Repository
public class FindEvidence {
    record Method(String methodId,String code,String name,String role,int definitionVersion,String stepRef) {}
    record Solution(String solutionKey,int version,List<String> methods,List<Method> methodEvidence) {}
    record Path(Solution summary,String steps) {}
    record Facts(Set<Long> points,List<Path> paths,boolean withdrawn) {}
    private final JdbcTemplate db;

    public FindEvidence(DataSource source) { db = new JdbcTemplate(source); }

    private static final String METHODS = """
            SELECT s.id,s.revision_id,s.part_key,s.evidence_ref,s.solution_key,s.solution_version,s.steps_json,s.review_status,
                   m.id AS method_id,m.subject AS method_subject,m.method_code,d.name,u.role,u.definition_version,u.step_ref,u.seq
            FROM (
                SELECT id,revision_id,part_key,evidence_ref,solution_key,solution_version,steps_json,review_status,
                    ROW_NUMBER() OVER(PARTITION BY revision_id,part_key,solution_key ORDER BY solution_version DESC) AS rn
                FROM kb_question_solution WHERE revision_id IN (%s) %s
            ) s
            LEFT JOIN kb_question_solution_method u ON u.solution_revision_id=s.id
            LEFT JOIN kb_method m ON m.id=u.method_id AND m.status='ACTIVE'
            LEFT JOIN kb_method_revision d ON d.method_id=m.id AND d.definition_version=u.definition_version
                  AND d.review_status='VERIFIED'
            WHERE s.rn=1
            ORDER BY s.id,u.seq
            """;

    @FunctionalInterface
    interface Batch {
        Facts read(Long revision,String part,String subject,List<Long> whole,List<String> prerequisites);
    }

    private record Scope(Long revision, String subject) {}
    private record Key(Long revision, String part) {}
    private record Point(Key key, String subject) {}

    private static String marks(int size) {
        return String.join(",", java.util.Collections.nCopies(size, "?"));
    }

    private static Key key(Map<String,Object> row) {
        return new Key(((Number)row.get("revision_id")).longValue(), (String)row.get("part_key"));
    }

    /** A single candidate window, used only inside the caller's read transaction. */
    Batch batch(List<KbQuestion> questions) {
        return batch(questions, null, null);
    }

    Batch batch(List<KbQuestion> questions, MethodScope scope, String subjectFilter) {
        if (questions.size() > 32) { throw new IllegalArgumentException("找题证据批次超过候选窗口"); }
        Set<Scope> scopes = new LinkedHashSet<>();
        Set<Long> ids = new LinkedHashSet<>();
        for (var q : questions) {
            if (q.getContentRevisionId() != null) {
                scopes.add(new Scope(q.getContentRevisionId(), q.getSubject()));
                ids.add(q.getContentRevisionId());
            }
        }
        Map<Point,Set<Long>> points = new LinkedHashMap<>();
        Map<Key,List<Map<String,Object>>> answers = new LinkedHashMap<>();
        if (!ids.isEmpty()) {
            String params = marks(ids.size());
            String sql = """
                    SELECT p.revision_id,p.part_key,p.kp_id,k.subject
                    FROM kb_question_part_kp p JOIN kb_kp k ON k.id=p.kp_id
                    WHERE p.revision_id IN (%s)
                    """;
            for (var row : db.queryForList(sql.formatted(params), ids.toArray())) {
                var point = new Point(key(row), (String)row.get("subject"));
                points.computeIfAbsent(point, unused -> new LinkedHashSet<>()).add(((Number)row.get("kp_id")).longValue());
            }
            for (var row : db.queryForList(METHODS.formatted(params, ""), ids.toArray())) {
                answers.computeIfAbsent(key(row), unused -> new ArrayList<>()).add(row);
            }
        }
        var allowed = scope == null ? null : allowedMethods(answers, scope.select(db, subjectFilter));
        return (revision, part, subject, whole, prerequisites) -> {
            var selected = wholePoints(part, whole);
            if (revision == null) { return new Facts(selected, List.of(), false); }
            if (subject == null || !scopes.contains(new Scope(revision, subject))) {
                return new Facts(Set.of(), List.of(), true);
            }
            var key = new Key(revision, part);
            if (!part.isEmpty()) { selected.addAll(points.getOrDefault(new Point(key, subject), Set.of())); }
            var rows = new ArrayList<>(answers.getOrDefault(key, List.of()));
            for (String prior : new LinkedHashSet<>(prerequisites)) {
                if (!part.equals(prior)) { rows.addAll(answers.getOrDefault(new Key(revision, prior), List.of())); }
            }
            return resolve(selected, part, subject, prerequisites, rows, allowed);
        };
    }

    private Set<MethodPositions.Key> allowedMethods(Map<Key,List<Map<String,Object>>> answers,
                                                    MethodScope.Selection selection) {
        Set<String> ids = new LinkedHashSet<>();
        for (var rows : answers.values()) {
            for (var row : rows) {
                if (row.get("method_id") != null) { ids.add(row.get("method_id").toString()); }
            }
        }
        return MethodPositions.learned(db, ids, selection);
    }

    private static Set<Long> wholePoints(String part, List<Long> whole) {
        Set<Long> points = new LinkedHashSet<>();
        if (part.isEmpty() && whole != null) { points.addAll(whole); }
        return points;
    }

    Facts read(Long revision,String part,String subject,List<Long> whole) {
        return read(revision,part,subject,whole,List.of());
    }

    Facts read(Long revision,String part,String subject,List<Long> whole,List<String> prerequisites) {
        Set<Long> points = wholePoints(part, whole);
        if (revision==null) { return new Facts(points,List.of(),false); }
        if (!part.isEmpty()) {
            points.addAll(db.queryForList("SELECT p.kp_id FROM kb_question_part_kp p JOIN kb_kp k ON k.id=p.kp_id "
                    +"WHERE p.revision_id=? AND p.part_key=? AND k.subject=?",Long.class,revision,part,subject));
        }
        List<Object> bind = new ArrayList<>();
        bind.add(revision);
        bind.add(part);
        bind.addAll(prerequisites);
        String sql = METHODS.formatted("?", "AND part_key IN (" + marks(prerequisites.size()+1) + ")");
        return resolve(points, part, subject, prerequisites, db.queryForList(sql, bind.toArray()), null);
    }

    private static Facts resolve(Set<Long> points, String part, String subject, List<String> prerequisites,
                                 List<Map<String,Object>> rows, Set<MethodPositions.Key> allowed) {
        Map<Long,Path> paths = new LinkedHashMap<>();
        Set<Long> incomplete = new LinkedHashSet<>();
        boolean withdrawn = false;
        Map<Long,String> scopes = new LinkedHashMap<>();
        for (Map<String,Object> row : rows) {
            if (conflicted(row)) { return new Facts(points,List.of(),true); }
            if (!"VERIFIED".equals(row.get("review_status"))) {
                withdrawn |= part.equals(row.get("part_key")) && "WITHDRAWN".equals(row.get("review_status"));
                continue;
            }
            long id = ((Number)row.get("id")).longValue();
            if (row.get("name")==null || row.get("method_code")==null
                    || subject == null || !subject.equals(row.get("method_subject"))
                    || allowed != null && !allowed.contains(new MethodPositions.Key(row.get("method_id").toString(),
                            ((Number)row.get("definition_version")).intValue()))) {
                incomplete.add(id);
                continue;
            }
            scopes.put(id,(String)row.get("part_key"));
            var path = paths.computeIfAbsent(id,unused -> new Path(
                    new Solution((String)row.get("solution_key"),((Number)row.get("solution_version")).intValue(),
                            new ArrayList<>(),new ArrayList<>()), String.valueOf(row.get("steps_json"))));
            var m = new Method(row.get("method_id").toString(),(String)row.get("method_code"),
                    (String)row.get("name"),(String)row.get("role"),((Number)row.get("definition_version")).intValue(),
                    (String)row.get("step_ref"));
            path.summary().methodEvidence().add(m);
            path.summary().methods().add(m.name());
        }
        incomplete.forEach(paths::remove);
        paths.values().removeIf(p->p.summary().methodEvidence().stream().noneMatch(m->"MAIN".equals(m.role())));
        Set<String> eligible = new LinkedHashSet<>();
        paths.keySet().forEach(id -> eligible.add(scopes.get(id)));
        if (!eligible.containsAll(prerequisites)) { return new Facts(points,List.of(),true); }
        paths.keySet().removeIf(id -> !part.equals(scopes.get(id)));
        return new Facts(points,List.copyOf(paths.values()),withdrawn);
    }

    private static boolean conflicted(Map<String,Object> row) {
        if ("CONFLICT".equals(row.get("review_status"))) { return true; }
        String proof=String.valueOf(row.get("evidence_ref"));
        if (!"PENDING".equals(row.get("review_status")) || !proof.startsWith("{")) { return false; }
        try {
            var gaps=com.alibaba.fastjson2.JSON.parseObject(proof).getJSONArray("gaps");
            return gaps!=null && gaps.contains("CONFLICT");
        } catch (com.alibaba.fastjson2.JSONException malformed) {
            return true;
        }
    }

    List<Long> connected(String kind,String code,String subject) {
        if ("KP".equals(kind)) {
            return db.queryForList("""
                SELECT DISTINCT h.public_question_id FROM kb_question_part_kp p
                JOIN kb_question_content_revision r ON r.id=p.revision_id
                JOIN kb_question_content h ON h.id=r.content_id AND h.current_revision_id=r.id
                JOIN kb_kp k ON k.id=p.kp_id
                WHERE k.id=? AND k.subject=? AND h.public_question_id IS NOT NULL LIMIT 32
                """,Long.class,Long.valueOf(code),subject);
        }
        return db.queryForList("""
            SELECT DISTINCT h.public_question_id FROM kb_method m
            JOIN kb_question_solution_method u ON u.method_id=m.id
            JOIN kb_question_solution s ON s.id=u.solution_revision_id
            JOIN kb_question_content_revision r ON r.id=s.revision_id
                JOIN kb_question_content h ON h.id=r.content_id AND h.current_revision_id=r.id
            WHERE m.method_code=? AND m.status='ACTIVE' AND m.subject=? AND s.review_status='VERIFIED'
                AND h.public_question_id IS NOT NULL LIMIT 32
            """, Long.class,code,subject);
    }
}
