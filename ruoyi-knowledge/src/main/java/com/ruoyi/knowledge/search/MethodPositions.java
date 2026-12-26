package com.ruoyi.knowledge.search;

import com.ruoyi.knowledge.search.TeachingEvidence.Binding;
import com.ruoyi.knowledge.search.TeachingEvidence.Definition;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** All directory and question reads use the same live evidence checks. No write or inference on read. */
final class MethodPositions {
    record Key(String methodId, int version) { }
    private record Location(Key key, Binding binding) { }

    private static final String FROM = """
            FROM kb_method_outline_node b
            JOIN kb_outline_node n ON n.id=b.node_id AND n.row_version=b.node_version AND n.outline_id=b.outline_id
            JOIN kb_outline o ON o.id=n.outline_id AND o.row_version=b.outline_version
            WHERE o.catalog_kind='TEXTBOOK' AND o.status='CONFIRMED'
              AND (b.kp_id IS NULL OR EXISTS (
                SELECT 1 FROM kb_outline_node_kp x JOIN kb_kp k ON k.id=x.kp_id
                 WHERE x.node_id=b.node_id AND x.kp_id=b.kp_id AND k.row_version=b.kp_version AND k.subject=o.subject))
            """;

    private MethodPositions() { }

    static String exists(MethodScope.Selection selection) {
        return " AND EXISTS (SELECT 1 " + FROM + selection.sql()
                + " AND o.subject=m.subject AND b.method_id=m.id AND b.definition_version=d.definition_version)";
    }

    static List<Definition> attach(JdbcTemplate db, List<Definition> values, MethodScope.Selection selection,
                                   boolean restricted) {
        var ids = values.stream().filter(v -> "ACTIVE".equals(v.status()) && "VERIFIED".equals(v.reviewStatus()))
                .map(Definition::methodId).distinct().toList();
        if (ids.isEmpty()) { return restricted ? List.of() : values; }
        String projection = """
                SELECT b.method_id,b.definition_version,o.id,n.id,o.title,n.title,o.subject,
                       o.textbook_version,o.grade,o.term,o.edition
                """;
        var args = new ArrayList<>(selection.args());
        args.addAll(ids);
        var locations = db.query(projection + FROM + selection.sql() + " AND b.method_id IN ("
                + MethodScope.marks(ids.size()) + ") ORDER BY o.grade,o.term,o.textbook_version,o.id,n.sort_order,n.id",
                (r, i) -> new Location(new Key(r.getString(1), r.getInt(2)),
                        new Binding(r.getString(3), r.getString(4), r.getString(5), r.getString(6),
                                r.getString(7), r.getString(8), r.getString(9), r.getString(10), r.getString(11))),
                args.toArray());
        Map<Key,List<Binding>> byDefinition = new LinkedHashMap<>();
        for (var row : locations) {
            byDefinition.computeIfAbsent(row.key(), key -> new ArrayList<>()).add(row.binding());
        }
        var result = new ArrayList<Definition>();
        for (var value : values) {
            var positions = byDefinition.getOrDefault(new Key(value.methodId(), value.definitionVersion()), List.of());
            if (!positions.isEmpty()) { result.add(value.withBindings(List.copyOf(positions))); }
            else if (!restricted) { result.add(value); }
        }
        return List.copyOf(result);
    }

    /** Fetch one set for the entire candidate window, including auxiliary and prerequisite methods. */
    static Set<Key> learned(JdbcTemplate db, Collection<String> ids, MethodScope.Selection selection) {
        if (ids.isEmpty()) { return Set.of(); }
        String query = """
                SELECT m.id,d.definition_version FROM kb_method m
                JOIN kb_method_revision d ON d.method_id=m.id AND d.review_status='VERIFIED'
                 WHERE m.status='ACTIVE' AND m.id IN (%s)
                   AND NOT EXISTS (SELECT 1 FROM kb_method_revision nx WHERE nx.method_id=m.id
                       AND nx.definition_version>d.definition_version AND nx.review_status='VERIFIED')
                """;
        var args = new ArrayList<Object>(ids);
        args.addAll(selection.args());
        return Set.copyOf(db.query(query.formatted(MethodScope.marks(ids.size())) + exists(selection),
                (r, i) -> new Key(r.getString(1), r.getInt(2)), args.toArray()));
    }
}
