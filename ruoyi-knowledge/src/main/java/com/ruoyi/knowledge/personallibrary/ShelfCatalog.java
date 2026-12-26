package com.ruoyi.knowledge.personallibrary;

import static com.ruoyi.knowledge.personallibrary.LibraryData.check;
import com.ruoyi.knowledge.personallibrary.LibraryModels.ShelfFolder;
import com.ruoyi.knowledge.personallibrary.LibraryModels.ShelfNode;
import com.ruoyi.knowledge.personallibrary.LibraryModels.ShelfPage;
import com.ruoyi.knowledge.personallibrary.LibraryModels.ShelfRow;
import com.ruoyi.knowledge.personallibrary.LibraryModels.ShelfType;
import com.ruoyi.knowledge.personallibrary.mapper.ShelfBrowseMapper;
import com.ruoyi.knowledge.personallibrary.mapper.ShelfBrowseMapper.Entry;
import com.ruoyi.knowledge.productlibrary.ProductLibraryModels.WorkSummary;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** The DB returns only the requested works plus aggregated counts. This per-request index
 *  restores the breadcrumb and exposes siblings only for leaves, including empty searches. */
final class ShelfCatalog {
    private static final List<String> ORDER = List.of("WORKSHEET", "HANDOUT", "EXAM_PAPER", "SPECIAL_PRACTICE",
            "DAILY_PRACTICE", "VARIANT_PRACTICE", "KNOWLEDGE_SHEET", "COURSEWARE", "TEACHING_PLAN",
            "WRONG_COLLECTION", "OTHER");
    private static final List<String> LABELS = List.of("练习", "讲义", "试卷", "专项练习", "每日打卡",
            "举一反三", "知识清单", "课件", "教案", "错题收集", "其他");
    private final int page;
    private final int size;
    private final String folder;
    private final String resource;
    private final List<String> terms;
    private final Map<String, Entry> nodes = new HashMap<>();
    private final Map<String, Long> counts = new HashMap<>();

    ShelfCatalog(int page, int size, String q, String folder, String resource) {
        check(page > 0 && size > 0 && size <= 100, "页码须为正数，页长为1至100", 400);
        check(q.length() <= 300, "名称条件过长", 400);
        check(folder.length() <= 100 && resource.length() <= 40, "书架筛选条件过长", 400);
        this.terms = Arrays.stream(q.strip().toLowerCase(Locale.ROOT).split("(?U)\\s+"))
                .filter(s -> !s.isEmpty()).distinct().toList();
        check(terms.size() <= 16, "最多可搜索16个关键词", 400);
        this.page = page;
        this.size = size;
        this.folder = folder.strip();
        this.resource = "ALL".equals(resource.strip()) ? "" : resource.strip();
    }

    List<WorkSummary> fetch(ShelfBrowseMapper mapper) {
        var works = new ArrayList<WorkSummary>();
        for (var e : mapper.browse((long) (page - 1) * size, size, terms, folder, resource)) {
            switch (e.kind) {
                case "TYPE" -> counts.put(e.keyId, e.population);
                case "FOLDER" -> nodes.put(e.keyId, e);
                case "WORK" -> works.add(new WorkSummary(e.keyId,
                        e.label == null ? "未命名资料" : e.label.replaceFirst("\\s*[-—·]\\s*(学生版|题目版)$", "").strip(),
                        e.subject, e.resourceType, e.versionId, e.versionNo, String.valueOf(e.product),
                        List.of(), 0, 0, e.updatedAt));
                default -> throw new IllegalStateException("未知书架查询行");
            }
        }
        check(folder.isEmpty() || nodes.containsKey(folder), "书架目录不存在，请刷新后重试", 404);
        return works;
    }

    private List<ShelfFolder> children(String parent, boolean selected) {
        return nodes.values().stream().filter(n -> parent.equals(n.parentKey))
                .filter(n -> !selected || n.selected > 0)
                .map(n -> new ShelfFolder(n.keyId, n.label, selected ? n.selected : n.population))
                .sorted(java.util.Comparator.comparing(ShelfFolder::id)).toList();
    }

    ShelfPage page(List<ShelfRow> rows) {
        var path = new ArrayList<ShelfNode>();
        for (String key = folder; !key.isEmpty(); ) {
            var node = nodes.get(key);
            check(node != null && path.size() < nodes.size(), "书架目录已变化，请刷新", 409);
            path.add(new ShelfNode(key, node.label));
            key = node.parentKey;
        }
        Collections.reverse(path);
        var siblings = !folder.isEmpty() && children(folder, false).isEmpty()
                ? children(nodes.get(folder).parentKey, false) : List.<ShelfFolder>of();
        long all = counts.values().stream().mapToLong(Long::longValue).sum();
        var types = new ArrayList<ShelfType>();
        types.add(new ShelfType("ALL", "全部", all));
        var codes = new LinkedHashSet<>(ORDER);
        codes.addAll(counts.keySet());
        for (var code : codes) {
            if (!code.equals(resource) && !counts.containsKey(code)) { continue; }
            int i = ORDER.indexOf(code);
            types.add(new ShelfType(code, i < 0 ? code : LABELS.get(i), counts.getOrDefault(code, 0L)));
        }
        long total = resource.isEmpty() ? all : counts.getOrDefault(resource, 0L);
        return new ShelfPage(rows, total, page, size, path, children(folder, true), siblings, types);
    }
}
