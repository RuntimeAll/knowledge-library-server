package com.ruoyi.knowledge.solution;

import com.alibaba.fastjson2.JSON;
import com.ruoyi.knowledge.composition.CompositionRules;
import com.ruoyi.knowledge.solution.SolutionContract.Actor;
import com.ruoyi.knowledge.solution.SolutionContract.Item;
import com.ruoyi.knowledge.solution.SolutionContract.Pin;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import static com.ruoyi.knowledge.solution.SolutionContract.number;

@Repository
public class ImpactQueries {
    private final JdbcTemplate jdbc;

    public ImpactQueries(DataSource source) {
        jdbc = new JdbcTemplate(source);
        jdbc.setQueryTimeout(3);
    }

    List<Item> children(Pin pin, int limit, int offset) {
        return jdbc.query("""
                SELECT d.child_question_id FROM kb_question_derivation d
                  JOIN kb_question q ON q.id=d.child_question_id
                WHERE d.parent_question_id=? AND q.status NOT IN ('DELETED','DISABLED')
                ORDER BY d.child_question_id LIMIT ? OFFSET ?
                """, (rs, i) -> new Item(rs.getString(1), null, null, null, null,
                pin.questionId(), "UNVERIFIED", "已确认直接子题，父子关系未冻结母题版本与小问。"),
                number(pin.questionId()), limit, offset);
    }

    record Page(List<Item> items, boolean limited) { }

    // There is no historical per-slot reverse index. Inspect a bounded set of indexed current links first.
    Page papers(Pin pin, int limit, int offset) {
        long question = number(pin.questionId());
        boolean outside = Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM kb_material_version v WHERE NOT EXISTS (
                    SELECT 1 FROM kb_material_item i WHERE i.material_id=v.material_id AND i.question_id=?))
                """, Boolean.class, question));
        var docs = jdbc.query("""
                SELECT i.material_id,v.structure_version,v.structure_json
                FROM kb_material_item i
                LEFT JOIN kb_material_version v ON v.material_id=i.material_id
                WHERE i.question_id=? ORDER BY i.material_id,v.structure_version DESC LIMIT 65
                """, (rs, i) -> new Paper(rs.getString(1), rs.getString(2), rs.getString(3)), question);
        var items = new java.util.ArrayList<Item>();
        boolean limited = outside || docs.size() > 64;
        int skipped = 0;
        for (var paper : docs.stream().limit(64).toList()) {
            var positions = positions(paper.document(), paper.id(), paper.version(), pin.questionId());
            if (positions == null) {
                if (skipped++ >= offset) {
                    items.add(new Item(paper.id(), paper.version(), null, null, null,
                            pin.questionId(), "UNVERIFIED", "仅有试卷引用，题位或历史结构待核。"));
                }
                if (items.size() == limit) { break; }
                continue;
            }
            for (var slot : positions.entrySet()) {
                if (skipped++ >= offset) {
                    items.add(new Item(paper.id(), paper.version(), slot.getKey(), slot.getValue(), null,
                            pin.questionId(), "UNVERIFIED", "有卷版和题位，历史题版与采用内容待核。"));
                }
                if (items.size() == limit) { break; }
            }
            if (items.size() == limit) { break; }
        }
        return new Page(List.copyOf(items), limited);
    }

    private record Paper(String id, String version, String document) { }

    private static Map<String, Integer> positions(String raw, String id, String version, String question) {
        Map<String, Integer> positions = new LinkedHashMap<>();
        if (raw == null) { return null; }
        try {
            var paper = JSON.parseObject(raw);
            if (!CompositionRules.SCHEMA.equals(paper.getString("schemaVersion"))
                    || !id.equals(paper.getString("compositionId"))
                    || !version.equals(paper.getString("structureVersion"))) { return null; }
            var slots = CompositionRules.orderedSlots(CompositionRules.validate(paper, false));
            for (int i = 0; i < slots.size(); i++) {
                var slot = slots.get(i);
                if (question.equals(Long.toString(slot.questionId()))) { positions.put(slot.key(), i + 1); }
            }
            return positions;
        } catch (RuntimeException invalidHistoricalStructure) {
            return null;
        }
    }

    // content_hash on the job item digests the entire snapshot. It is not the approval hash.
    private static final String FROZEN = """
            JSON_UNQUOTE(JSON_EXTRACT(r.snapshot_json,'$.approvalEvidence.questionId')) AS frozen_id,
            JSON_UNQUOTE(JSON_EXTRACT(r.snapshot_json,'$.approvalEvidence.contentHash')) AS proof,
            JSON_UNQUOTE(JSON_EXTRACT(r.snapshot_json,'$.approvalEvidence.rowVersion')) AS frozen_row,
            JSON_UNQUOTE(JSON_EXTRACT(r.snapshot_json,'$.question.id')) AS actual_id,
            JSON_UNQUOTE(JSON_EXTRACT(r.snapshot_json,'$.question.rowVersion')) AS actual_row,
            JSON_UNQUOTE(JSON_EXTRACT(r.snapshot_json,'$.question.contentRevisionId')) AS revision_id,
            r.question_row_version
            """;

    List<Item> renders(Pin pin, Actor actor, int limit, int offset) {
        String sql = "SELECT r.job_id AS object_id, NULL AS version_id,r.seq,NULL AS locator," + FROZEN + """
                FROM kb_render_job_item r JOIN kb_render_job j ON j.id=r.job_id
                WHERE r.question_id=? AND (? OR j.actor_user_id=?)
                ORDER BY r.job_id,r.seq LIMIT ? OFFSET ?
                """;
        return jdbc.query(sql, (rs, i) -> frozen(pin, rs), number(pin.questionId()), actor.admin(),
                actor.id(), limit, offset);
    }

    List<Item> products(Pin pin, int limit, int offset) {
        String sql = """
                SELECT COALESCE(w.id,p.id) AS object_id,v.id AS version_id,q.seq,
                       CASE WHEN q.item_locator REGEXP '^[A-Za-z0-9_.-]{1,64}:[0-9]{1,9}$'
                            THEN q.item_locator END AS locator,
                """ + FROZEN + """
                FROM kb_product_question q
                JOIN kb_product p ON p.id=q.product_id
                LEFT JOIN kb_product_work_member m ON m.product_id=p.id
                LEFT JOIN kb_product_work_version v ON v.id=m.version_id
                LEFT JOIN kb_product_work w ON w.id=v.work_id
                LEFT JOIN kb_render_job_item r ON r.job_id=p.render_job_id AND r.seq=q.seq
                      AND r.question_id=q.question_id AND r.question_row_version=q.question_row_version
                      AND JSON_UNQUOTE(JSON_EXTRACT(r.snapshot_json,'$.question.stemHash'))=q.stem_hash
                WHERE q.question_id=? AND (m.id IS NULL OR (w.id IS NOT NULL AND v.state='READY'))
                ORDER BY q.product_id,v.id,q.seq,m.id LIMIT ? OFFSET ?
                """;
        return jdbc.query(sql, (rs, i) -> frozen(pin, rs), number(pin.questionId()), limit, offset);
    }

    private static Item frozen(Pin pin, ResultSet rs) throws SQLException {
        boolean match = pin.partKey().isEmpty() && pin.questionId().equals(rs.getString("frozen_id"))
                && pin.questionId().equals(rs.getString("actual_id"))
                && pin.rowVersion().equals(rs.getString("question_row_version"))
                && pin.rowVersion().equals(rs.getString("actual_row"))
                && pin.rowVersion().equals(rs.getString("frozen_row"))
                && pin.contentRevisionId().equals(rs.getString("revision_id"))
                && pin.contentHash().equals(rs.getString("proof"));
        return new Item(rs.getString("object_id"), rs.getString("version_id"), null,
                rs.getInt("seq"), rs.getString("locator"), pin.questionId(), match ? "AFFECTED" : "UNVERIFIED",
                match ? "采用整题，冻结题版、修订和资格摘要相符。" : "存在题目引用，缺少本版或本问的实际采用依据。");
    }
}
