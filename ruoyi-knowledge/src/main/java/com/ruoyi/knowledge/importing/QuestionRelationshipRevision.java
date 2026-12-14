package com.ruoyi.knowledge.importing;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.importing.mapper.QuestionV2Mapper;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** Replaces the relationships in a draft's existing V2 snapshot. */
public final class QuestionRelationshipRevision {
    static final String INTENT = "reviseLinks";
    private static final Set<String> FIELDS = Set.of("kpIds", "primaryKpId", "chapterRefs");

    private QuestionRelationshipRevision() {}

    public static long positiveId(JsonNode value, String field) {
        return QuestionV2Validator.id(value, false, field);
    }

    public static void requireRevision(Long current, long expected) {
        if (current == null) {
            throw new ServiceException("缺少可核对的当前内容修订，须待核", 409);
        }
        if (current != expected) {
            throw new ServiceException("内容修订已变化，请重新读取版本", 409);
        }
    }

    public static void validate(JsonNode metadata, JsonNode missingReason, String path) {
        QuestionV2Validator.require(metadata.isObject() && metadata.size() == FIELDS.size() && FIELDS.stream().allMatch(metadata::has),
                path + " 须显式提交 kpIds、primaryKpId 和 chapterRefs");
        JsonNode points = metadata.path("kpIds");
        QuestionV2Validator.require(points.isArray() && points.size() <= 200, path + ".kpIds 须为数组且最多 200 条");
        Set<Long> seen = new HashSet<>();
        for (JsonNode point : points) {
            QuestionV2Validator.require(seen.add(positiveId(point, path + ".kpIds")), path + ".kpIds 重复");
        }
        if (!metadata.path("primaryKpId").isNull()) {
            QuestionV2Validator.require(
                    seen.contains(positiveId(metadata.path("primaryKpId"), path + ".primaryKpId")),
                    path + ".primaryKpId 须包含在 kpIds");
        }
        JsonNode chapters = metadata.path("chapterRefs");
        QuestionV2Validator.require(chapters.isArray(), path + ".chapterRefs 须为数组");
        if (!chapters.isEmpty()) {
            QuestionV2Extensions.validateChapters(chapters, path);
        }
        if (points.isEmpty() || !missingReason.isMissingNode() && !missingReason.isNull()) {
            QuestionV2Validator.text(missingReason, 2000, "missingKnowledgePointReason");
        }
    }

    public static List<Long> points(JsonNode metadata) {
        return metadata.path("kpIds").valueStream().map(value -> positiveId(value, "kpIds")).toList();
    }

    public static void validateReferences(QuestionV2Mapper mapper, JsonNode metadata, String subject) {
        List<Long> points = points(metadata);
        if (!points.isEmpty() && mapper.countPointsBySubject(points, subject) != points.size()) {
            throw new ServiceException("kpIds 须引用同学科的有效考点", 400);
        }
        List<Long> nodes = metadata.path("chapterRefs").valueStream()
                .map(ref -> positiveId(ref.path("nodeId"), "chapterRefs.nodeId")).toList();
        if (!nodes.isEmpty() && mapper.countChaptersBySubject(nodes, subject) != nodes.size()) {
            throw new ServiceException("chapterRefs 须引用同学科的已确认教材章节", 400);
        }
    }

    public static boolean replace(ObjectNode snapshot, JsonNode patch, JsonNode missingReason) {
        if (!(snapshot.get("metadata") instanceof ObjectNode metadata)) {
            throw new ServiceException("当前内容没有可核对的 V2 题元，须待核", 409);
        }
        ObjectNode updated = metadata.deepCopy();
        var ids = updated.putArray("kpIds");
        List<Long> points = points(patch);
        points.forEach(id -> ids.add(Long.toString(id)));
        if (patch.path("primaryKpId").isNull()) {
            updated.remove("primaryKpId");
        } else {
            updated.put("primaryKpId", Long.toString(positiveId(patch.path("primaryKpId"), "primaryKpId")));
        }
        updated.remove("chapterRefs");
        if (!patch.path("chapterRefs").isEmpty()) {
            var chapters = updated.putArray("chapterRefs");
            for (JsonNode ref : patch.path("chapterRefs")) {
                chapters.addObject().put("nodeId", Long.toString(positiveId(ref.path("nodeId"), "chapterRefs.nodeId")))
                        .put("role", ref.path("role").asString());
            }
        }
        String reason = points.isEmpty() ? missingReason.asString() : null;
        JsonNode prior = snapshot.path("sourceSnapshot").path("missingKnowledgePointReason");
        if (metadata.equals(updated) && Objects.equals(reason, prior.asString(null))) {
            return false;
        }
        snapshot.set("metadata", updated);
        if (snapshot.path("sourceSnapshot") instanceof ObjectNode source) {
            if (reason == null) {
                source.remove("missingKnowledgePointReason");
            } else {
                source.put("missingKnowledgePointReason", reason);
            }
        } else if (reason != null) {
            snapshot.putObject("sourceSnapshot").put("missingKnowledgePointReason", reason);
        }
        return true;
    }
}
