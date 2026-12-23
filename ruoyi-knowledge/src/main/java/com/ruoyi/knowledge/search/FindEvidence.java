package com.ruoyi.knowledge.search;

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
            SELECT s.id,s.part_key,s.evidence_ref,s.solution_key,s.solution_version,s.steps_json,s.review_status,
                   m.id AS method_id,m.method_code,d.name,u.role,u.definition_version,u.step_ref,u.seq
            FROM (
                SELECT id,part_key,evidence_ref,solution_key,solution_version,steps_json,review_status,
                    ROW_NUMBER() OVER(PARTITION BY part_key,solution_key ORDER BY solution_version DESC) AS rn
                FROM kb_question_solution WHERE revision_id=? AND part_key IN (%s)
            ) s
            LEFT JOIN kb_question_solution_method u ON u.solution_revision_id=s.id
            LEFT JOIN kb_method m ON m.id=u.method_id AND m.subject=? AND m.status='ACTIVE'
            LEFT JOIN kb_method_revision d ON d.method_id=m.id AND d.definition_version=u.definition_version
                  AND d.review_status='VERIFIED'
            WHERE s.rn=1
            ORDER BY s.id,u.seq
            """;

    Facts read(Long revision,String part,String subject,List<Long> whole) {
        return read(revision,part,subject,whole,List.of());
    }

    Facts read(Long revision,String part,String subject,List<Long> whole,List<String> prerequisites) {
        Set<Long> points = new LinkedHashSet<>();
        if (part.isEmpty() && whole!=null) { points.addAll(whole); }
        if (revision==null) { return new Facts(points,List.of(),false); }
        if (!part.isEmpty()) {
            points.addAll(db.queryForList("SELECT p.kp_id FROM kb_question_part_kp p JOIN kb_kp k ON k.id=p.kp_id "
                    +"WHERE p.revision_id=? AND p.part_key=? AND k.subject=?",Long.class,revision,part,subject));
        }
        Map<Long,Path> paths = new LinkedHashMap<>();
        Set<Long> incomplete = new LinkedHashSet<>();
        boolean withdrawn = false;
        Map<Long,String> scopes = new LinkedHashMap<>();
        List<Object> bind = new ArrayList<>();
        bind.add(revision);
        bind.add(part);
        bind.addAll(prerequisites);
        bind.add(subject);
        String sql=METHODS.formatted(String.join(",",java.util.Collections.nCopies(prerequisites.size()+1,"?")));
        for (Map<String,Object> row : db.queryForList(sql,bind.toArray())) {
            if (conflicted(row)) { return new Facts(points,List.of(),true); }
            if (!"VERIFIED".equals(row.get("review_status"))) {
                withdrawn |= part.equals(row.get("part_key")) && "WITHDRAWN".equals(row.get("review_status"));
                continue;
            }
            long id = ((Number)row.get("id")).longValue();
            if (row.get("name")==null || row.get("method_code")==null) {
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
