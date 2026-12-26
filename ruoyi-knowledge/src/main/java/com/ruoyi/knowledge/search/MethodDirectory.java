package com.ruoyi.knowledge.search;

import com.ruoyi.knowledge.search.TeachingEvidence.Definition;
import com.ruoyi.knowledge.search.index.MethodSimilarity;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Method lookup is advisory. Only the finder may qualify a question for selection. */
public final class MethodDirectory {
    private final JdbcTemplate db;

    MethodDirectory(JdbcTemplate db) {
        this.db = db;
    }

    public record Example(String questionId, String contentRevisionId, String partKey, String solutionId,
                          String stepRef, int definitionVersion, String status, String questionStatus, String methodCode) { }
    public record Page(List<Example> items, String next) { }

    private static final String PROJECTION = """
            SELECT m.id,m.method_code,m.subject,m.parent_code,m.status,d.definition_version,d.review_status,
                   d.name,d.applies_when,d.reasoning,d.prerequisites,d.boundary_note
            FROM kb_method m JOIN kb_method_revision d ON m.id=d.method_id
            WHERE m.subject=? AND m.status<>'RETIRED'
              AND ((m.status='ACTIVE' AND d.review_status='VERIFIED')
                   OR (? AND d.review_status='PENDING'))
              AND NOT EXISTS (SELECT 1 FROM kb_method_revision nx
                   WHERE nx.method_id=m.id AND nx.definition_version>d.definition_version
                     AND nx.review_status=d.review_status)
            """;
    private static final String LABEL = """
            AND (LOCATE(?,d.name)>0 OR CONVERT(m.method_code USING utf8mb4) COLLATE utf8mb4_bin=? OR EXISTS (
                SELECT 1 FROM kb_method_alias a WHERE a.subject=m.subject AND a.method_id=m.id
                  AND a.scope_key='' AND a.normalized_text=? AND a.status='VERIFIED'))
            """;
    private static final String BY_LABEL = LABEL + """
            ORDER BY (CONVERT(m.method_code USING utf8mb4) COLLATE utf8mb4_bin=?) DESC,(d.name=?) DESC,m.id,d.definition_version DESC
            """;

    private List<Definition> definitions(String sql, Object... args) {
        return db.query(sql, (r, i) -> new Definition(r.getString(1), r.getString(2), r.getString(3),
                r.getString(4), r.getString(5), r.getInt(6), r.getString(7), r.getString(8), r.getString(9),
                r.getString(10), r.getString(11), r.getString(12), List.of()), args);
    }

    List<Definition> lookup(String subject, String keyword, boolean review) {
        return lookup(subject, keyword, review, MethodScope.parse(Map.of()));
    }

    List<Definition> lookup(String subject, String keyword, boolean review, MethodScope scope) {
        String course = FindRequest.text(subject, 40);
        FindRequest.verify(!review || !scope.constrained(), "教材范围只支持已核解法");
        String word = scope.constrained() && (keyword == null || keyword.isBlank())
                ? null : FindRequest.text(keyword, 160);
        var selection = scope.select(db, course);
        if (scope.constrained()) {
            String query = PROJECTION + MethodPositions.exists(selection);
            var args = new ArrayList<Object>(List.of(course, false));
            args.addAll(selection.args());
            if (word != null) {
                query += BY_LABEL;
                args.addAll(List.of(word, word, FindIntent.normalize(word), word, word));
            } else {
                query += " ORDER BY m.id";
            }
            var matches = definitions(query + " LIMIT 100", args.toArray());
            return MethodPositions.attach(db, matches, selection, true);
        }
        var matches = byLabel(course, word, review);
        return MethodPositions.attach(db, matches, selection, false);
    }

    private List<Definition> byLabel(String course, String word, boolean review) {
        var matches = definitions(PROJECTION + BY_LABEL + " LIMIT 20", course, review, word, word,
                FindIntent.normalize(word), word, word);
        if (!matches.isEmpty() || !review) {
            return matches;
        }
        var ids = MethodSimilarity.candidates(db, course, word);
        if (ids.isEmpty()) {
            return List.of();
        }
        String marks = String.join(",", java.util.Collections.nCopies(ids.size(), "?"));
        var args = new java.util.ArrayList<Object>(List.of(course, false));
        args.addAll(ids);
        Map<String,Definition> entries = definitions(PROJECTION + " AND m.id IN (" + marks + ")", args.toArray())
                .stream().collect(Collectors.toMap(Definition::methodId, Function.identity()));
        return ids.stream().map(String::valueOf).map(entries::get).filter(java.util.Objects::nonNull).toList();
    }

    // Cursor advances by solution, even for a method used in several steps of the same answer.
    private static final String EXAMPLES = """
            SELECT q.id,r.id,s.part_key,s.id,sm.step_ref,sm.definition_version,s.review_status,q.status,m.method_code
              FROM kb_method m
              JOIN kb_question_solution_method sm ON sm.method_id=m.id
              JOIN kb_method_revision d ON d.method_id=m.id AND d.definition_version=sm.definition_version
              JOIN kb_question_solution s ON s.id=sm.solution_revision_id
              JOIN kb_question_content_revision r ON r.id=s.revision_id
              JOIN kb_question_content c ON c.id=r.content_id AND c.current_revision_id=r.id
              JOIN kb_question q ON q.id=c.public_question_id AND q.subject=m.subject
             WHERE m.subject=? AND m.method_code=? AND m.status='ACTIVE' AND d.review_status='VERIFIED'
               AND q.content_kind='EXERCISE' AND s.id>?
               AND ((s.review_status='VERIFIED' AND q.status='READY' AND s.review_ref IS NOT NULL)
                 OR (q.status='DRAFT' AND s.review_status='PENDING' AND BINARY q.create_by=BINARY ?
                     AND BINARY s.create_by=BINARY ?))
               AND NOT EXISTS (SELECT 1 FROM kb_question_solution n
                    WHERE n.revision_id=s.revision_id AND n.part_key=s.part_key
                      AND n.solution_key=s.solution_key AND n.solution_version>s.solution_version)
               AND NOT EXISTS (SELECT 1 FROM kb_question_solution_method first_link
                    WHERE first_link.solution_revision_id=s.id AND first_link.method_id=m.id
                      AND first_link.seq<sm.seq)
             ORDER BY s.id LIMIT ?
            """;

    Page examples(String subject, String methodCode, String after, int limit, String author) {
        String code = FindRequest.text(methodCode, 64);
        FindRequest.verify(code.matches("[A-Z][A-Z0-9_]{0,63}"), "请指定解法编码");
        int size = FindRequest.count(limit);
        var rows = db.query(EXAMPLES, (r, i) -> new Example(r.getString(1), r.getString(2), r.getString(3),
                r.getString(4), r.getString(5), r.getInt(6), r.getString(7), r.getString(8), r.getString(9)),
                FindRequest.text(subject, 40), code, FindRequest.version(after), author, author, size + 1);
        if (rows.size() <= size) {
            return new Page(rows, "");
        }
        return new Page(List.copyOf(rows.subList(0, size)), rows.get(size - 1).solutionId());
    }
}
