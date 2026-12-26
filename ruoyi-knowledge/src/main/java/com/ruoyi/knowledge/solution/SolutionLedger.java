package com.ruoyi.knowledge.solution;

import com.alibaba.fastjson2.JSON;
import com.ruoyi.knowledge.solution.SolutionContract.Actor;
import com.ruoyi.knowledge.solution.SolutionContract.Link;
import com.ruoyi.knowledge.solution.SolutionContract.Method;
import com.ruoyi.knowledge.solution.SolutionContract.Pin;
import com.ruoyi.knowledge.solution.SolutionContract.Review;
import com.ruoyi.knowledge.solution.SolutionContract.Save;
import com.ruoyi.knowledge.solution.SolutionContract.Step;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;
import static com.ruoyi.knowledge.solution.SolutionContract.current;
import static com.ruoyi.knowledge.solution.SolutionContract.number;

/** 读每条路径的最新一版，撤回时也不能回落到旧版。所有写操作在题目锁内完成。 */
@Repository
public class SolutionLedger {
    private final NamedParameterJdbcTemplate db;

    public SolutionLedger(DataSource source) {
        var jdbc = new JdbcTemplate(source);
        jdbc.setQueryTimeout(4);
        db = new NamedParameterJdbcTemplate(jdbc);
    }

    record Evidence(String reference, String actorId, Pin pin, List<String> gaps) { }
    record Stamp(String reference, String actorId, String decision, String at, String previous) { }
    record Entry(long id, String part, String key, int version, List<Step> steps, String conclusion,
                 String author, String status, Evidence evidence, Stamp stamp, List<Method> methods) {
        List<Link> links() { return methods.stream().map(Method::link).toList(); }

        boolean ownedBy(Actor actor) {
            return Long.toString(actor.id()).equals(evidence.actorId()) || actor.name().equalsIgnoreCase(author);
        }

        boolean repeats(Save save, Actor actor) {
            return Long.toString(actor.id()).equals(evidence.actorId()) && save.pin().equals(evidence.pin())
                    && save.steps().equals(steps) && save.methods().equals(links()) && save.conclusion().equals(conclusion)
                    && save.gaps().equals(evidence.gaps()) && save.evidenceRef().equals(evidence.reference());
        }
    }

    record Scope(String subject, String status) {
        boolean ready() { return "READY".equals(status); }
    }

    Scope scope(Pin pin, boolean lock) {
        String sql = """
                SELECT q.subject,q.status FROM kb_question q
                JOIN kb_question_content c ON c.public_question_id=q.id
                JOIN kb_question_content_revision r ON r.content_id=c.id AND r.id=c.current_revision_id
                WHERE q.id=:id AND q.row_version=:version AND r.id=:rev
                """;
        var rows = db.query(sql + (lock ? " FOR UPDATE" : ""),
                Map.of("id", number(pin.questionId()), "version", SolutionContract.version(pin.rowVersion()),
                        "rev", number(pin.contentRevisionId())), (rs, n) -> new Scope(rs.getString(1), rs.getString(2)));
        current(rows.size() == 1 && rows.get(0).subject() != null);
        return rows.get(0);
    }

    void lockMethods(List<Link> links, String subject) {
        if (links.isEmpty()) { return; }
        List<Object[]> pairs = links.stream().map(l -> new Object[]{number(l.methodId()), l.definitionVersion()}).toList();
        var valid = db.query("""
                SELECT m.id, r.definition_version FROM kb_method m
                JOIN kb_method_revision r ON r.method_id=m.id
                WHERE (m.id, r.definition_version) IN (:pairs)
                  AND m.subject=:subject AND m.status='ACTIVE' AND r.review_status='VERIFIED'
                ORDER BY m.id,r.definition_version FOR SHARE
                """, Map.of("pairs", pairs, "subject", subject), (rs, i) -> rs.getString(1) + "/" + rs.getString(2));
        for (var link : links) { current(valid.contains(link.methodId() + "/" + link.definitionVersion())); }
    }

    private static final String LATEST = """
            WITH ranked AS (
              SELECT id, part_key, solution_key, solution_version, steps_json, conclusion, create_by,
                     review_status, evidence_ref, review_ref,
                     ROW_NUMBER() OVER(PARTITION BY part_key,solution_key ORDER BY solution_version DESC) AS rn
              FROM kb_question_solution WHERE revision_id=:revision AND part_key IN (:parts)
            )
            SELECT s.*, u.seq, u.method_id, u.definition_version, u.role, u.step_ref, d.name
            FROM ranked s
            LEFT JOIN kb_question_solution_method u ON u.solution_revision_id=s.id
            LEFT JOIN kb_method m ON m.id=u.method_id AND m.subject=:subject AND m.status='ACTIVE'
            LEFT JOIN kb_method_revision d ON d.method_id=m.id AND d.definition_version=u.definition_version
                  AND d.review_status='VERIFIED'
            WHERE s.rn=1 ORDER BY s.id,u.seq
            """;

    List<Entry> latest(Pin pin, String subject) {
        var parts = new ArrayList<>(pin.requiresPartKeys());
        parts.add(pin.partKey());
        var params = Map.of("parts", parts, "subject", subject, "revision", number(pin.contentRevisionId()));
        return db.query(LATEST, params, rs -> {
            var result = new LinkedHashMap<Long, Entry>();
            while (rs.next()) {
                long id = rs.getLong("id");
                if (!result.containsKey(id)) { result.put(id, entry(rs, id)); }
                if (rs.getObject("seq") != null) {
                    result.get(id).methods().add(new Method(rs.getInt("seq"), rs.getString("method_id"),
                            rs.getInt("definition_version"), rs.getString("name"), rs.getString("role"),
                            rs.getString("step_ref")));
                }
            }
            return List.copyOf(result.values());
        });
    }

    private Entry entry(ResultSet rs, long id) throws SQLException {
        String proof = rs.getString("evidence_ref");
        String review = rs.getString("review_ref");
        Evidence evidence = proof.startsWith("{") ? JSON.parseObject(proof, Evidence.class)
                : new Evidence(safeRef(proof), null, null, List.of("EVIDENCE_MISSING"));
        Stamp stamp = review == null ? null : review.startsWith("{") ? JSON.parseObject(review, Stamp.class)
                : new Stamp(safeRef(review), null, null, null, null);
        return new Entry(id, rs.getString("part_key"), rs.getString("solution_key"), rs.getInt("solution_version"),
                steps(rs.getString("steps_json")), rs.getString("conclusion"),
                rs.getString("create_by"), rs.getString("review_status"), evidence, stamp, new ArrayList<>());
    }

    private List<Step> steps(String raw) {
        var source = JSON.parseArray(raw);
        List<Step> steps = new ArrayList<>();
        for (int i = 0; i < source.size(); i++) {
            if (source.get(i) instanceof String text) { steps.add(new Step(Integer.toString(i + 1), text)); }
            else { steps.add(source.getObject(i, Step.class)); }
        }
        return steps;
    }

    private String safeRef(String ref) {
        return SolutionContract.reference(ref) ? ref : null;
    }

    long insert(Save save, Actor actor) {
        var params = new MapSqlParameterSource()
                .addValue("revision", number(save.pin().contentRevisionId())).addValue("part", save.pin().partKey())
                .addValue("path", save.solutionKey()).addValue("version", save.expectedSolutionVersion() + 1)
                .addValue("steps", JSON.toJSONString(save.steps())).addValue("answer", save.conclusion())
                .addValue("evidence", JSON.toJSONString(new Evidence(save.evidenceRef(), Long.toString(actor.id()),
                        save.pin(), save.gaps()))).addValue("author", actor.name());
        var key = new GeneratedKeyHolder();
        current(db.update("""
                INSERT INTO kb_question_solution
                  (revision_id,part_key,solution_key,solution_version,steps_json,conclusion,evidence_ref,create_by)
                VALUES (:revision,:part,:path,:version,:steps,:answer,:evidence,:author)
                """, params, key, new String[]{"id"}) == 1 && key.getKey() != null);
        long id = key.getKey().longValue();
        if (!save.methods().isEmpty()) {
            var batch = new ArrayList<MapSqlParameterSource>();
            for (var link : save.methods()) {
                batch.add(new MapSqlParameterSource().addValue("id", id).addValue("seq", batch.size() + 1)
                        .addValue("method", number(link.methodId())).addValue("version", link.definitionVersion())
                        .addValue("role", link.role()).addValue("step", link.stepRef()));
            }
            db.batchUpdate("""
                    INSERT INTO kb_question_solution_method
                      (solution_revision_id,seq,method_id,definition_version,role,step_ref)
                    VALUES (:id,:seq,:method,:version,:role,:step)
                    """, batch.toArray(MapSqlParameterSource[]::new));
        }
        return id;
    }

    void decide(Entry row, Review review, Actor actor) {
        decide(row, review, Long.toString(actor.id()));
    }

    void certify(Entry row, Review review) {
        current("PENDING".equals(row.status()) && "VERIFIED".equals(review.decision())
                && !TeachingDefinitionStore.SYSTEM.equalsIgnoreCase(row.author()));
        decide(row, review, TeachingDefinitionStore.SYSTEM);
    }

    private void decide(Entry row, Review review, String reviewer) {
        var stamp = new Stamp(review.reviewRef(), reviewer, review.decision(),
                Instant.now().toString(), row.stamp() == null ? null : JSON.toJSONString(row.stamp()));
        current(db.update("""
                UPDATE kb_question_solution SET review_status=:newStatus,review_ref=:review
                WHERE id=:id AND solution_version=:version AND review_status=:expected
                """, Map.of("newStatus", review.decision(), "review", JSON.toJSONString(stamp),
                "id", row.id(), "version", review.expectedSolutionVersion(), "expected", row.status())) == 1);
    }
}
