package com.ruoyi.knowledge.solution;

import com.ruoyi.knowledge.search.FindAliases;
import com.ruoyi.knowledge.search.TeachingEvidence;
import com.ruoyi.knowledge.solution.TeachingRules.Decision;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import static com.ruoyi.knowledge.solution.SolutionContract.current;

/** Exact, code-owned definitions only. Neither names from the CLI nor candidate IDs confer approval. */
@Repository
public class TeachingDefinitionStore {
    static final String SYSTEM = "__system_teaching_rule_v1__";
    private static final String VERIFIED = "VERIFIED";
    private static final String PENDING = "PENDING";
    private static final String METHOD = "METHOD";
    private static final String SUBJECT = "MATH";
    private final JdbcTemplate db;
    private final TeachingEvidence teaching;
    private final FindAliases aliases;

    public TeachingDefinitionStore(DataSource source, TeachingEvidence teaching, FindAliases aliases) {
        this.db = new JdbcTemplate(source);
        db.setQueryTimeout(4);
        this.teaching = teaching;
        this.aliases = aliases;
    }

    record Target(String id, int version) {}
    private record Existing(String id, String author, String state, int version, String review, String name,
                            String applies, String reasoning, String boundary, boolean restricted) {
        boolean matches(Decision rule) {
            return !restricted && rule.name().equals(name) && rule.applies().equals(applies)
                    && rule.reasoning().equals(reasoning) && rule.boundary().equals(boundary);
        }
    }

    private List<Existing> lookup(String code) {
        return db.query("""
                SELECT m.id,d.create_by,m.status,d.definition_version,d.review_status,d.name,
                       d.applies_when,d.reasoning,d.boundary_note,
                       (m.subject<>'MATH' OR m.parent_code IS NOT NULL OR d.prerequisites IS NOT NULL) AS restricted
                FROM kb_method m JOIN kb_method_revision d ON d.method_id=m.id
                WHERE m.method_code=? ORDER BY d.definition_version DESC LIMIT 1 FOR UPDATE
                """, (r,n) -> new Existing(r.getString(1), r.getString(2), r.getString(3), r.getInt(4),
                r.getString(5), r.getString(6), r.getString(7), r.getString(8), r.getString(9), r.getBoolean(10)), code);
    }

    Target resolve(Decision rule, String author, String reference, boolean preview) {
        var found = lookup(rule.code());
        if (found.isEmpty()) {
            if (!db.queryForList("""
                    SELECT r.method_id FROM kb_method_revision r JOIN kb_method m ON m.id=r.method_id
                    WHERE r.name=? AND r.review_status IN ('PENDING','VERIFIED')
                      AND m.subject='MATH' AND m.status<>'RETIRED' LIMIT 1
                    """, Long.class, rule.name()).isEmpty()) { return null; }
            if (preview) { return new Target("", 1); }
            var proposal = Map.<String,Object>of("methodCode", rule.code(), "subject", SUBJECT,
                    "name", rule.name(), "appliesWhen", rule.applies(), "reasoning", rule.reasoning(),
                    "boundaryNote", rule.boundary(), "expectedDefinitionVersion", 0, "evidenceRef", reference);
            teaching.propose(proposal, author);
            found = lookup(rule.code());
        }
        current(found.size() == 1);
        var row = found.get(0);
        if (!row.matches(rule)) { return null; }
        Target target = new Target(row.id(), row.version());
        if ("ACTIVE".equals(row.state()) && VERIFIED.equals(row.review())) { return target; }
        if (!"DRAFT".equals(row.state()) || row.version() != 1 || !PENDING.equals(row.review())
                || !author.equals(row.author())) { return null; }
        if (!preview) {
            var verified = teaching.review(row.id(), Map.of("definitionVersion", row.version(),
                    "decision", VERIFIED, "reviewRef", reference + ":definition"), SYSTEM);
            current(VERIFIED.equals(verified.status()) && row.version() == verified.version());
        }
        return target;
    }

    void aliases(Decision rule, Target target, String observed, String author, String reference) {
        boolean permitted = switch (rule.code()) {
            case "MATH_TOTAL_DIFF" -> "总分差法".equals(observed) || "总和相减法".equals(observed);
            case "MATH_REPEAT_COUNT" -> "两两求和法".equals(observed);
            default -> false;
        };
        if (!permitted || !available(observed)) { return; }
        var added = aliases.add(Map.of("type", METHOD, "subject", SUBJECT, "word", observed,
                "targetId", target.id(), "kind", "OLD_NAME", "scope", "", "source", reference), author);
        current(PENDING.equals(added.status()));
        var approved = teaching.alias(METHOD, added.id(), Map.of("subject", SUBJECT, "word", observed,
                "targetId", target.id(), "decision", VERIFIED, "reviewRef", reference + ":alias"), SYSTEM);
        current(VERIFIED.equals(approved.status()));
    }

    private boolean available(String text) {
        return db.queryForList("""
                SELECT id FROM kb_method_alias WHERE subject='MATH' AND normalized_text=? LIMIT 1 FOR UPDATE
                """, Long.class, text).isEmpty() && db.queryForList("""
                SELECT r.method_id FROM kb_method_revision r JOIN kb_method m ON r.method_id=m.id
                WHERE r.name=? AND m.subject='MATH' LIMIT 1
                """, Long.class, text).isEmpty();
    }
}
