package com.ruoyi.knowledge.search;

import com.ruoyi.knowledge.service.impl.TextbookOptions;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.ruoyi.knowledge.search.FindRequest.verify;

/** A book locates a method on a teaching timeline; its parent code only classifies it. */
record MethodScope(Long book, Long chapter, String version, String grade, String term, boolean learned) {
    private static final Set<String> NAMES = Set.of("outlineId", "chapterNodeId", "grade", "term",
            "textbookVersion", "scope");

    static MethodScope parse(Map<String,String> options) {
        verify(options != null && NAMES.containsAll(options.keySet()), "解法目录含未知范围");
        var mode = options.getOrDefault("scope", "EXACT");
        verify("LEARNED".equals(mode) || "EXACT".equals(mode), "解法范围只接受 EXACT 或 LEARNED");
        Long id = number(options, "outlineId");
        Long node = number(options, "chapterNodeId");
        String grade = value(options, "grade");
        String term = value(options, "term");
        TextbookOptions.validate(grade, term);
        String version = TextbookOptions.normalizeVersion(value(options, "textbookVersion"));
        boolean learned = "LEARNED".equals(mode);
        verify(node == null || id != null, "请同时指定章节所在的教材大纲");
        verify(!learned || id != null || grade != null && version != null, "已学范围须指定大纲，或教材版本和年级");
        return new MethodScope(id, node, version, grade, term, learned);
    }

    private static String value(Map<String,String> options, String name) {
        return options.containsKey(name) ? FindRequest.text(options.get(name), 40) : null;
    }

    private static Long number(Map<String,String> options, String name) {
        return options.containsKey(name) ? FindRequest.id(options.get(name)) : null;
    }

    boolean constrained() {
        return book != null || grade != null || term != null || version != null;
    }

    record Selection(String sql, List<Object> args) { }
    record Node(long id, long parent, int order) { }
    private record Book(String subject, String version, String grade, String term) { }

    Selection select(JdbcTemplate db, String subject) {
        var args = new ArrayList<Object>();
        var current = new StringBuilder();
        boolean hasBook = book != null;
        Book target = hasBook ? book(db, subject) : new Book(subject, version, grade, term);
        if (hasBook) {
            current.append(" AND o.id=?");
            args.add(book);
            if (chapter != null) {
                var nodes = db.query("SELECT id, parent_id, sort_order FROM kb_outline_node WHERE outline_id=?",
                        (r, i) -> new Node(r.getLong(1), r.getLong(2), r.getInt(3)), book);
                var included = chapters(nodes, chapter, learned);
                current.append(" AND n.id IN (").append(marks(included.size())).append(")");
                args.addAll(included);
            }
        } else {
            if (grade != null) { current.append(" AND o.grade=?"); args.add(grade); }
            if (term != null) { current.append(" AND o.term=?"); args.add(term); }
        }
        if (learned) {
            verify(target.version() != null && !target.version().isBlank() && target.grade() != null
                    && target.term() != null || !hasBook, "教材缺少版本、年级或学期，无法推断已学范围");
            TextbookOptions.validate(target.grade(), target.term());
            // G1..G9 are the same bounded codes used by the shared textbook catalog.
            current.insert(0, " AND ((1=1").append(") OR o.grade<?");
            args.add(target.grade());
            if ("SECOND".equals(target.term())) {
                current.append(" OR (o.grade=? AND o.term='FIRST')");
                args.add(target.grade());
            }
            current.append(") AND o.grade IN ('G1','G2','G3','G4','G5','G6','G7','G8','G9')")
                    .append(" AND o.term IN ('FIRST','SECOND')");
        }
        if (target.version() != null) { current.append(" AND o.textbook_version=?"); args.add(target.version()); }
        current.append(" AND o.subject=?");
        args.add(target.subject());
        return new Selection(current.toString(), List.copyOf(args));
    }

    private Book book(JdbcTemplate db, String subject) {
        var records = db.query("""
                SELECT subject,textbook_version,grade,term FROM kb_outline
                WHERE id=? AND catalog_kind='TEXTBOOK' AND status='CONFIRMED'
                """, (r, i) -> new Book(r.getString(1), r.getString(2), r.getString(3), r.getString(4)), book);
        verify(records.size() == 1, "未找到已确认的教材大纲");
        var target = records.get(0);
        verify((subject == null || subject.equals(target.subject()))
                && (version == null || version.equals(target.version()))
                && (grade == null || grade.equals(target.grade()))
                && (term == null || term.equals(target.term())), "学科、教材版本或年级学期与大纲冲突");
        return target;
    }

    /** Only strictly earlier siblings are known to be taught. Ties and ancestors are not proof. */
    static Set<Long> chapters(Collection<Node> nodes, long current, boolean learned) {
        var byId = new HashMap<Long,Node>();
        var children = new HashMap<Long,List<Node>>();
        for (var n : nodes) {
            byId.put(n.id(), n);
            children.computeIfAbsent(n.parent(), k -> new ArrayList<>()).add(n);
        }
        verify(byId.containsKey(current), "章节不属于指定教材");
        var roots = new ArrayList<Long>();
        roots.add(current);
        var ancestors = new LinkedHashSet<Long>();
        for (long cursor = current; cursor != 0; ) {
            var child = byId.get(cursor);
            verify(child != null && ancestors.add(cursor), "教材章节关系异常，无法判断学习进度");
            if (learned) {
                for (var sibling : children.get(child.parent())) {
                    if (sibling.order() < child.order()) { roots.add(sibling.id()); }
                }
            }
            cursor = child.parent();
        }
        var ids = new LinkedHashSet<Long>();
        for (int i = 0; i < roots.size(); i++) {
            long id = roots.get(i);
            if (ids.add(id)) {
                for (var child : children.getOrDefault(id, List.of())) { roots.add(child.id()); }
            }
        }
        return ids;
    }

    static String marks(int count) {
        return String.join(",", java.util.Collections.nCopies(count, "?"));
    }
}
