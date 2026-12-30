package com.ruoyi.knowledge.growth;

import com.ruoyi.knowledge.growth.GrowthDefinitions.Request;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import javax.sql.DataSource;
import java.text.Normalizer;
import java.util.Locale;
import java.util.Objects;

import static com.ruoyi.knowledge.growth.GrowthDefinitions.current;

/** A short transaction rechecks names, identity and the reviewed textbook position before any write. */
@Repository
public class GrowthDefinitionStore {
    record Chapter(long nodeVersion) {}
    record ExistingPoint(long id, long version, boolean linked) {}
    record ExistingMethod(long id, int version) {}
    private final JdbcTemplate db;

    public GrowthDefinitionStore(DataSource source) {
        db = new JdbcTemplate(source);
        db.setQueryTimeout(5);
    }

    Chapter chapter(Request r) {
        var rows = db.query("""
                SELECT n.row_version FROM kb_outline o
                JOIN kb_outline_node n ON n.outline_id=o.id
                WHERE o.id=? AND n.id=? AND o.row_version=? AND o.subject=?
                  AND o.status='CONFIRMED' AND o.catalog_kind='TEXTBOOK' FOR UPDATE
                """, (rs, i) -> new Chapter(rs.getLong(1)), r.outlineId(), r.nodeId(), r.outlineVersion(), r.subject());
        current(rows.size() == 1);
        return rows.get(0);
    }

    private static String normalize(String name) {
        return Normalizer.normalize(name, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT).replaceAll("\\s+", "");
    }

    private record Alias(long id, String status) {}

    /** An existing alias has to resolve uniquely in the approved subject. A stale or rejected one is not authority. */
    private void aliases(boolean point, String subject, String label, Long target) {
        String alias = point
                ? "SELECT kp_id, status FROM kb_kp_alias WHERE subject=? AND normalized_text=? LIMIT 2 FOR UPDATE"
                : "SELECT method_id, status FROM kb_method_alias WHERE subject=? AND normalized_text=? LIMIT 2 FOR UPDATE";
        var matches = db.query(alias, (rs, i) -> new Alias(rs.getLong(1), rs.getString(2)), subject, normalize(label));
        current(matches.isEmpty() || matches.size() == 1 && target != null
                && matches.get(0).id() == target && "VERIFIED".equals(matches.get(0).status()));
    }

    ExistingPoint point(Request r) {
        var p = r.point();
        // Lock only the explicit key on reuse. New definitions additionally check compacted spelling and descriptions.
        String condition = p.id() != null ? "k.id=?" : """
                (REGEXP_REPLACE(k.name,'[[:space:]]+','') COLLATE utf8mb4_0900_ai_ci=?
                 OR BINARY TRIM(k.description)=BINARY ?)
                """;
        Object[] args = p.id() == null
                ? new Object[]{r.outlineId(), r.nodeId(), r.subject(), normalize(p.name()), p.description()}
                : new Object[]{r.outlineId(), r.nodeId(), r.subject(), p.id()};
        var rows = db.query("""
                SELECT k.id,k.row_version,k.name,k.description,
                       EXISTS(SELECT 1 FROM kb_kp_outline b WHERE b.kp_id=k.id AND b.outline_id=?)
                       AND EXISTS(SELECT 1 FROM kb_outline_node_kp n WHERE n.kp_id=k.id AND n.node_id=?)
                FROM kb_kp k WHERE k.subject=? AND
                """ + condition + " LIMIT 2 FOR UPDATE", (rs, i) -> {
            current(p.name().equals(rs.getString(3)) && same(p.description(), rs.getString(4)));
            return new ExistingPoint(rs.getLong(1), rs.getLong(2), rs.getBoolean(5));
        }, args);
        current(rows.size() == 1 || rows.isEmpty() && p.id() == null);
        var match = rows.isEmpty() ? null : rows.get(0);
        aliases(true, r.subject(), p.name(), match == null ? null : match.id());
        return match;
    }

    private static boolean same(String supplied, String actual) {
        return supplied == null || Objects.equals(supplied, actual);
    }

    ExistingMethod method(Request r) {
        var m = r.method();
        var rows = db.query("""
                SELECT m.id,d.definition_version,m.status,d.review_status,d.name,d.applies_when,d.reasoning,d.boundary_note
                FROM kb_method m JOIN kb_method_revision d ON d.method_id=m.id
                WHERE m.subject=? AND m.method_code=? ORDER BY d.definition_version DESC LIMIT 1 FOR UPDATE
                """, (rs, i) -> {
            current("ACTIVE".equals(rs.getString(3)) && "VERIFIED".equals(rs.getString(4))
                    && m.name().equals(rs.getString(5)) && same(m.appliesWhen(), rs.getString(6))
                    && same(m.reasoning(), rs.getString(7)) && same(m.boundaryNote(), rs.getString(8)));
            return new ExistingMethod(rs.getLong(1), rs.getInt(2));
        }, r.subject(), m.code());
        ExistingMethod found = rows.isEmpty() ? null : rows.get(0);
        if (m.id() != null) {
            current(found != null && m.id() == found.id() && m.version() == found.version());
        } else {
            // Include rejected, superseded, pending and retired records. Do not issue a fresh code to bypass a decision.
            current(db.queryForList("""
                    SELECT m.id FROM kb_method m JOIN kb_method_revision d ON d.method_id=m.id
                    WHERE m.subject=? AND m.id<>?
                      AND REGEXP_REPLACE(d.name,'[[:space:]]+','') COLLATE utf8mb4_0900_ai_ci=?
                    LIMIT 1 FOR UPDATE
                    """, Long.class, r.subject(), found == null ? 0L : found.id(), normalize(m.name())).isEmpty());
        }
        aliases(false, r.subject(), m.name(), found == null ? null : found.id());
        aliases(false, r.subject(), m.code(), found == null ? null : found.id());
        return found;
    }

    private String reference(Request r, Chapter c, ExistingPoint p, ExistingMethod m) {
        var refs = db.queryForList("""
                SELECT evidence FROM kb_method_outline_node
                WHERE method_id=? AND definition_version=? AND node_id=? AND node_version=?
                  AND outline_id=? AND outline_version=? AND kp_id=? AND kp_version=? FOR UPDATE
                """, String.class, m.id(), m.version(), r.nodeId(), c.nodeVersion(), r.outlineId(),
                r.outlineVersion(), p.id(), p.version());
        return refs.isEmpty() ? null : refs.get(0);
    }

    boolean reviewed(Request r, Chapter c, ExistingPoint p, ExistingMethod m, String ref) {
        if (ref.equals(reference(r, c, p, m))) return true;
        // A different point may already carry the chapter proof. Retain it and recover by this point's receipt.
        return r.point().id() == null && p.version() == 0 && c.nodeVersion() == r.nodeVersion() + 1
                && !db.queryForList("SELECT id FROM kb_kp WHERE id=? AND row_version=0 AND remark=? FOR UPDATE",
                         Long.class, p.id(), ref).isEmpty()
                && bound(r, c, p, m);
    }

    boolean bound(Request r, Chapter c, ExistingPoint p, ExistingMethod m) {
        // One position per method, revision and chapter. Preserve another valid proof at that position.
        return !db.queryForList("""
                SELECT b.evidence FROM kb_method_outline_node b
                WHERE b.method_id=? AND b.definition_version=? AND b.node_id=? AND b.node_version=?
                  AND b.outline_id=? AND b.outline_version=?
                  AND (b.kp_id IS NULL OR EXISTS (
                    SELECT 1 FROM kb_outline_node_kp x JOIN kb_kp k ON k.id=x.kp_id
                    WHERE x.node_id=b.node_id AND x.kp_id=b.kp_id AND k.row_version=b.kp_version
                      AND k.subject=?)) FOR UPDATE
                """, String.class, m.id(), m.version(), r.nodeId(), c.nodeVersion(), r.outlineId(),
                r.outlineVersion(), r.subject()).isEmpty();
    }

    /** A pure addition moves two stamps. Advance only links valid immediately before this transaction. */
    void advancePositions(Request r, ExistingPoint p, boolean created) {
        db.update("""
                UPDATE kb_method_outline_node b
                  JOIN kb_outline_node n ON n.id=b.node_id AND n.outline_id=b.outline_id
                  JOIN kb_outline o ON o.id=b.outline_id AND o.row_version=b.outline_version
                  LEFT JOIN kb_outline_node_kp x ON x.node_id=b.node_id AND x.kp_id=b.kp_id
                  LEFT JOIN kb_kp k ON k.id=x.kp_id AND k.subject=o.subject
                   SET b.node_version=n.row_version,b.kp_version=k.row_version
                 WHERE (b.node_id=? OR b.kp_id=?) AND o.subject=? AND o.catalog_kind='TEXTBOOK'
                   AND o.status='CONFIRMED'
                   AND b.node_version=n.row_version-IF(n.id=?,1,0)
                   AND (b.kp_id IS NULL OR b.kp_version=k.row_version-IF(k.id=?,1,0))
                """, r.nodeId(), p.id(), r.subject(), r.nodeId(), created ? 0 : p.id());
    }

    void bind(Request r, Chapter c, ExistingPoint p, ExistingMethod m, String ref) {
        current(db.update("""
                INSERT INTO kb_method_outline_node(method_id,definition_version,node_id,node_version,
                    outline_id,outline_version,kp_id,kp_version,evidence) VALUES (?,?,?,?,?,?,?,?,?) AS incoming
                ON DUPLICATE KEY UPDATE node_version=incoming.node_version,outline_id=incoming.outline_id,
                    outline_version=incoming.outline_version,kp_id=incoming.kp_id,
                    kp_version=incoming.kp_version,evidence=incoming.evidence
                """, m.id(), m.version(), r.nodeId(), c.nodeVersion(), r.outlineId(), r.outlineVersion(),
                p.id(), p.version(), ref) > 0);
    }
}
