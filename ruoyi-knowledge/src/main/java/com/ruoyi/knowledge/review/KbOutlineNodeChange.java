package com.ruoyi.knowledge.review;

import com.ruoyi.knowledge.domain.KbOutlineNode;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;

/** Compares the chapter fields that affect textbook confirmation. */
public final class KbOutlineNodeChange {
    private KbOutlineNodeChange() {}

    public static boolean sameStructure(KbOutlineNode previous, KbOutlineNode request) {
        String title = request.getTitle() == null ? null : request.getTitle().strip();
        Long parent = Objects.equals(0L, request.getParentId()) ? null : request.getParentId();
        int order = request.getSortOrder() == null ? 0 : request.getSortOrder();
        return previous != null
                && Objects.equals(previous.getOutlineId(), request.getOutlineId())
                && Objects.equals(previous.getTitle(), title)
                && Objects.equals(previous.getParentId(), parent)
                && Objects.equals(previous.getSortOrder(), order);
    }

    public record Links(List<Long> added, List<Long> removed) {}

    public static Links links(List<Long> current, List<Long> requested) {
        if (requested == null) {
            return new Links(List.of(), List.of());
        }
        var existing = new HashSet<>(current);
        var desired = new HashSet<>(requested);
        return new Links(requested.stream().filter(id -> !existing.contains(id)).toList(),
                current.stream().filter(id -> !desired.contains(id)).toList());
    }
}
