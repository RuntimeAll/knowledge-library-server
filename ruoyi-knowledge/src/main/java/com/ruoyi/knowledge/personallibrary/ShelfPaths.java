package com.ruoyi.knowledge.personallibrary;

import static com.ruoyi.knowledge.personallibrary.LibraryData.check;
import static com.ruoyi.knowledge.personallibrary.LibraryData.uuid;

import com.ruoyi.knowledge.personallibrary.LibraryModels.Folder;
import com.ruoyi.knowledge.personallibrary.LibraryModels.ShelfNode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** The main product's declared textbook scope, independent of the picker filter or file name. */
final class ShelfPaths {
    private ShelfPaths() {}

    record Scope(long product, long book, String subject, String grade, String term, String title,
                 boolean confirmed, String kind, Long node) {}
    record Chapter(long book, long id, Long parent, String title) {}

    static String subjectName(String subject) {
        return switch (subject) {
            case "MATH" -> "数学";
            case "SCIENCE" -> "科学";
            case "CHINESE" -> "语文";
            case "ENGLISH" -> "英语";
            case "PHYSICS" -> "物理";
            case "CHEMISTRY" -> "化学";
            case "BIOLOGY" -> "生物";
            case "HISTORY" -> "历史";
            case "GEOGRAPHY" -> "地理";
            default -> subject;
        };
    }

    static String bookName(String grade, String term, String title) {
        if (grade != null && grade.matches("G[1-9]") && ("FIRST".equals(term) || "SECOND".equals(term))) {
            return "〇一二三四五六七八九".charAt(grade.charAt(1) - '0') + ("FIRST".equals(term) ? "上" : "下");
        }
        return title;
    }

    static List<ShelfNode> resolve(String subject, List<Scope> scopes, Map<Long, Chapter> nodes) {
        if (subject == null || subject.isBlank() || "UNKNOWN".equals(subject)) {
            if (scopes.isEmpty()) { return List.of(); }
            subject = scopes.get(0).subject();
            if (subject == null || subject.isBlank() || "UNKNOWN".equals(subject)) { return List.of(); }
            for (var scope : scopes) {
                if (!scope.confirmed() || !subject.equals(scope.subject())) { return List.of(); }
            }
        }
        var root = new ShelfNode("subject:" + subject, subjectName(subject));
        if (scopes.isEmpty()) { return List.of(root); }
        var first = scopes.get(0);
        for (var scope : scopes) {
            if (!scope.confirmed() || scope.book() != first.book() || !subject.equals(scope.subject())) {
                return List.of(root);
            }
        }
        var prefix = "outline:" + first.book();
        var result = new ArrayList<ShelfNode>();
        result.add(root);
        result.add(new ShelfNode(prefix, bookName(first.grade(), first.term(), first.title())));
        // Several chosen chapters share only their common ancestors. A broken path stops at the book.
        List<Chapter> shared = null;
        for (var scope : scopes) {
            if (!"CHAPTERS".equals(scope.kind()) || scope.node() == null) { return result; }
            var chain = new ArrayList<Chapter>();
            var seen = new HashSet<Long>();
            for (Long n = scope.node(); n != null && n != 0;) {
                Chapter chapter = nodes.get(n);
                if (!seen.add(n) || chapter == null || chapter.book() != scope.book()) { return result; }
                chain.add(chapter);
                n = chapter.parent();
            }
            Collections.reverse(chain);
            if (shared == null) { shared = chain; }
            else {
                int i = 0;
                while (i < shared.size() && i < chain.size() && shared.get(i).id() == chain.get(i).id()) { i++; }
                shared = shared.subList(0, i);
            }
            if (shared.isEmpty()) { return result; }
        }
        for (var chapter : shared) { result.add(new ShelfNode(prefix + ":" + chapter.id(), chapter.title())); }
        return result;
    }

    static String folder(LibraryTransaction tx, List<ShelfNode> path) {
        check(!path.isEmpty(), "资料尚未设置学科，请先在书架补齐", 409);
        // Retain the full shelf path for browsing. Only personal filing stops at the first chapter.
        if (path.size() > 3 && path.get(0).id().startsWith("subject:")
                && path.get(1).id().startsWith("outline:") && path.get(2).id().startsWith(path.get(1).id() + ":")) {
            path = path.subList(0, 3);
        }
        var folders = tx.folders();
        Map<String, Folder> byId = new HashMap<>();
        Map<String, Folder> bySource = new HashMap<>();
        for (var folder : folders) {
            byId.put(folder.folderId, folder);
            if (folder.outlineSourceKey != null) { bySource.put(folder.outlineSourceKey, folder); }
        }
        // A previously moved chapter is authoritative. Do not recreate its former parent chain.
        int start = path.size();
        while (start > 0 && !bySource.containsKey(path.get(start - 1).id())) { start--; }
        String parent = null;
        if (start > 0) {
            parent = bySource.get(path.get(start - 1).id()).folderId;
            Set<String> seen = new HashSet<>();
            for (String id = parent; id != null;) {
                var f = byId.get(id);
                check(f != null && seen.add(id), "个人目录不完整，请刷新后重试", 409);
                check(f.trashedAt == null, "请先从回收站恢复目录", 409);
                id = f.parentId;
            }
        }
        for (var node : path.subList(start, path.size())) {
            parent = bindOrCreate(tx, folders, parent, node).folderId;
        }
        return parent;
    }

    // Both entry points adopt a single unbound directory at this location, never an arbitrary namesake.
    static Folder bindOrCreate(LibraryTransaction tx, List<Folder> folders, String parent, ShelfNode node) {
        Folder found = null;
        boolean recycled = false;
        for (var folder : folders) {
            if (folder.outlineSourceKey != null || !Objects.equals(parent, folder.parentId)
                    || !node.name().equals(folder.name)) { continue; }
            if (folder.trashedAt != null) { recycled = true; }
            else {
                check(found == null, "同一位置有多个同名目录，请先整理", 409);
                found = folder;
            }
        }
        if (found == null) {
            check(!recycled, "请先从回收站恢复目录", 409);
            found = tx.createFolder(uuid(), parent, node.name(), node.id());
        } else {
            found.outlineSourceKey = node.id();
            tx.save(found);
        }
        return found;
    }
}
