package com.ruoyi.knowledge.importing;

import com.ruoyi.common.exception.ServiceException;
import java.math.BigDecimal;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/** Optional new-question metadata validated independently of the legacy three-band field. */
final class QuestionV2Extensions {
    private static final Set<String> SOURCES = Set.of("SOURCE_LEVEL", "SOURCE_COEFFICIENT", "AUTHOR_ESTIMATE", "MANUAL");
    private static final Set<String> VARIANTS = Set.of("NUMERIC", "CONTEXT", "QUESTION", "REPRESENTATION", "CONDITION", "REVERSE");
    private static final List<String> CREATE_ONLY = List.of("difficultyLevel", "difficultySource", "primaryKpId",
            "chapterRefs", "contextType");
    private static final List<BigDecimal> THRESHOLDS = List.of(new BigDecimal("0.90"), new BigDecimal("0.80"),
            new BigDecimal("0.50"), new BigDecimal("0.30"));

    private QuestionV2Extensions() {}

    static void validateCreateOnly(JsonNode metadata, String key) {
        if (CREATE_ONLY.stream().anyMatch(metadata::has)
                || metadata.path("methods").valueStream().anyMatch(method -> method.has("methodCode"))) {
            invalid(key + " 五档及新版题元元数据仅在新增或派生时填写");
        }
    }

    static void validate(JsonNode metadata, String creationKind, String key) {
        validateDifficulty(metadata, creationKind, key);
        if (metadata.hasNonNull("primaryKpId")) {
            long primary = QuestionV2Validator.id(metadata.path("primaryKpId"), false, key + ".primaryKpId");
            if (metadata.path("kpIds").valueStream().noneMatch(value ->
                    QuestionV2Validator.id(value, false, key + ".kpIds") == primary)) {
                invalid(key + ".primaryKpId 须包含在 kpIds");
            }
        }
        if (metadata.hasNonNull("contextType")) code(metadata.path("contextType"), key + ".contextType");
        if (metadata.hasNonNull("chapterRefs")) validateChapters(metadata.path("chapterRefs"), key);
    }

    private static void validateDifficulty(JsonNode metadata, String creationKind, String key) {
        boolean hasLevel = metadata.hasNonNull("difficultyLevel");
        boolean hasSource = metadata.hasNonNull("difficultySource");
        if (hasLevel != hasSource) invalid(key + ".difficultyLevel 与 difficultySource 须同时提供");
        if (!hasLevel) return;
        JsonNode level = metadata.path("difficultyLevel");
        if (!level.isIntegralNumber() || !level.canConvertToInt() || level.intValue() < 1 || level.intValue() > 5)
            invalid(key + ".difficultyLevel 须为 1 至 5 的整数");
        String source = metadata.path("difficultySource").asString();
        if (!SOURCES.contains(source)) invalid(key + ".difficultySource 无效");
        if (("AUTHORED".equals(creationKind) || "DERIVED".equals(creationKind))
                && !Set.of("AUTHOR_ESTIMATE", "MANUAL").contains(source)) {
            invalid(key + ".difficultySource 新编和派生题须独立定档");
        }
        if ("SOURCE_COEFFICIENT".equals(source)) {
            JsonNode coefficient = metadata.path("difficultyCoefficient");
            if (!coefficient.isNumber() || fromCoefficient(coefficient.decimalValue()) != level.intValue())
                invalid(key + ".difficultyLevel 与原始系数区间不符");
        }
    }

    private static int fromCoefficient(BigDecimal coefficient) {
        return 1 + (int) THRESHOLDS.stream().filter(bound -> coefficient.compareTo(bound) <= 0).count();
    }

    private static void validateChapters(JsonNode chapters, String key) {
        if (!chapters.isArray() || chapters.isEmpty() || chapters.size() > 100)
            invalid(key + ".chapterRefs 须为 1 至 100 条章节");
        int primary = 0;
        Set<Long> seen = new HashSet<>();
        for (JsonNode ref : chapters) {
            if (!ref.isObject() || ref.size() != 2 || !ref.has("nodeId"))
                invalid(key + ".chapterRefs 只允许 nodeId 和 role");
            String role = ref.path("role").asString();
            if (!Set.of("PRIMARY", "SECONDARY").contains(role)) invalid(key + ".chapterRefs.role 无效");
            if ("PRIMARY".equals(role)) primary++;
            if (!seen.add(QuestionV2Validator.id(ref.path("nodeId"), false, key + ".chapterRefs.nodeId")))
                invalid(key + ".chapterRefs.nodeId 重复");
        }
        if (primary != 1) invalid(key + ".chapterRefs 须有且仅有一个 PRIMARY");
    }

    static void code(JsonNode node, String key) {
        if (!node.isString() || !node.asString().matches("[A-Z][A-Z0-9_]{0,63}")) invalid(key + " 须为有效编码");
    }

    static void variantType(JsonNode node, String key) {
        if (!node.isString() || !VARIANTS.contains(node.asString())) invalid(key + ".variantType 无效");
    }

    private static void invalid(String message) {
        throw new ServiceException(message, 400);
    }
}
