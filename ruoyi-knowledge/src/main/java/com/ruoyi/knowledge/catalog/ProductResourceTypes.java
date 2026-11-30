package com.ruoyi.knowledge.catalog;

import java.util.List;

/** Product-only canonical taxonomy; source metadata and old frozen snapshots stay unchanged. */
public final class ProductResourceTypes {
    private ProductResourceTypes() { }
    public record Option(String value, String label, List<Option> children) { }
    public record Options(List<Option> resourceTypes) { }
    public static String canonical(String value) {
        return switch (value == null ? "UNKNOWN" : value) {
            case "WORKBOOK", "QUESTION_COLLECTION" -> "WORKSHEET";
            case "UNKNOWN", "HANDOUT", "ANSWER_EXPLANATION" -> "OTHER";
            case "LESSON_PLAN" -> "TEACHING_PLAN";
            default -> value;
        };
    }
    private static Option leaf(String value, String label) { return new Option(value, label, null); }
    public static Options options() {
        return new Options(List.of(new Option("WORKSHEET", "练习", List.of(
                leaf("SPECIAL_PRACTICE", "专项练习"), leaf("DAILY_PRACTICE", "每日打卡"), leaf("VARIANT_PRACTICE", "举一反三"))),
                leaf("EXAM_PAPER", "试卷"), leaf("KNOWLEDGE_SHEET", "知识清单"), leaf("COURSEWARE", "课件"),
                leaf("TEACHING_PLAN", "教案"), leaf("WRONG_COLLECTION", "错题收集"), leaf("OTHER", "其他")));
    }
}
