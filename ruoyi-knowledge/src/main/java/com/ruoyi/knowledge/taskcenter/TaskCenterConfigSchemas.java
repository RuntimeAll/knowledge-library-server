package com.ruoyi.knowledge.taskcenter;

import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.knowledge.taskcenter.TaskCenterModels.ConfigField;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.check;

/** Typed editable fields shared by configuration forms, submissions, and saved preferences. */
final class TaskCenterConfigSchemas {
    private static final List<String> SUBJECTS = List.of("MATH", "SCIENCE");
    private static final List<ConfigField> SCOPE = List.of(
            pick("subject", "学科", true, null, "MATH", "SCIENCE"),
            field("exerciseTypeCode", "练习类型", "text", true, "STANDARD", 64),
            field("textbookVersion", "教材", "text", false, null, 40),
            pick("grade", "年级", false, null, "G1", "G2", "G3", "G4", "G5", "G6", "G7", "G8", "G9"),
            pick("term", "学期", false, null, "FIRST", "SECOND"),
            field("outlineId", "教材大纲", "id", false, null, 19),
            field("knowledgePointIds", "考点", "ids", false, null, 200),
            number("targetPageCount", "目标页数", false, null, 1, 100));
    private static final ConfigField DIFFICULTY = pick("difficulty", "难度", true, "保持难度", "基础巩固", "保持难度", "稍作提升");
    private static final ConfigField ANSWER = pick("referenceAnswer", "核对答案", true, "INDEPENDENT_CHECK", "INDEPENDENT_CHECK", "PROVIDED");
    static final List<Entry> SEEDS = List.of(
            core("practice", "PRACTICE", "专项练习", List.of(
                    number("exerciseCount", "练习次数", true, 20, 1, 100),
                    number("questionsPerExercise", "每次小题数", true, 10, 1, 100), DIFFICULTY,
                    pick("purpose", "用途", true, "FOCUSED", "FOCUSED", "DAILY", "CLASSROOM"),
                    pick("cycleLabel", "分次标签", true, "BY_SEQUENCE", "BY_SEQUENCE", "BY_DATE"),
                    field("startDate", "开始日期", "date", false, null, 10))),
            core("variant", "VARIANT", "举一反三", List.of(
                    number("originalCount", "原题", true, 1, 0, 20),
                    number("variantCount", "同类变式", true, 2, 0, 20),
                    number("extensionCount", "提升拓展", true, 1, 0, 20), DIFFICULTY)),
            core("grading", "GRADING", "作业批改", List.of(
                    pick("gradingMode", "批改方式", true, "FINAL_ANSWER", "FINAL_ANSWER", "RUBRIC"), ANSWER,
                    pick("scoringRule", "评分细则", true, "NONE", "NONE", "PROVIDED"),
                    pick("explain", "批改说明", true, "VISIBLE_EVIDENCE", "VISIBLE_EVIDENCE", "MARK_ONLY"))),
            core("error-collection", "ERROR_COLLECTION", "错题收集", List.of(
                    pick("grouping", "分组方式", true, "ACTUAL_QUESTION_TYPE", "ACTUAL_QUESTION_TYPE", "SOURCE_ORDER", "KNOWLEDGE_POINT"),
                    pick("cleaning", "净题处理", true, "REMOVE_HANDWRITING_KEEP_FULL_QUESTION",
                            "REMOVE_HANDWRITING_KEEP_FULL_QUESTION", "KEEP_RESPONSE_FOR_REVIEW"), ANSWER,
                    pick("analysisReport", "独立分析报告", true, "SEPARATE", "SEPARATE", "NONE"))),
            legacy("intake", "INTAKE", "题目录入"),
            legacy("courseware", "COURSEWARE", "课件制作"),
            legacy("knowledge", "KNOWLEDGE", "知识整理"),
            legacy("lesson-plan", "LESSON_PLAN", "教案制作"),
            legacy("generic", "ADHOC", "临时任务"));

    record Entry(String skillId, String taskType, String displayName, boolean core, List<String> subjects, List<ConfigField> fields) {
        String schemaVersion() { return fields.isEmpty() ? null : "task-config/" + taskType + "/1"; }
    }
    private TaskCenterConfigSchemas() { }

    static List<Entry> entries(String extensions) {
        if (extensions == null || extensions.isBlank()) { return SEEDS; }
        var extra = com.alibaba.fastjson2.JSON.parseArray(extensions, Entry.class);
        check(extra.size() <= 50, "扩展资料类型过多", 400);
        var types = new java.util.HashSet<String>(); var skills = new java.util.HashSet<String>();
        SEEDS.forEach(entry -> { types.add(entry.taskType()); skills.add(entry.skillId()); });
        for (var entry : extra) {
            check(entry != null && entry.taskType() != null && entry.taskType().matches("[A-Z][A-Z0-9_]{0,31}")
                    && types.add(entry.taskType()) && entry.skillId() != null && entry.skillId().matches("[a-z0-9-]{1,32}")
                    && skills.add(entry.skillId()) && entry.displayName() != null && !entry.displayName().isBlank()
                    && !entry.core() && entry.subjects() != null && SUBJECTS.containsAll(entry.subjects())
                    && entry.fields() != null && entry.fields().size() <= 40, "扩展资料类型登记无效", 400);
            var keys = new java.util.HashSet<String>();
            for (var field : entry.fields()) {
                check(field != null && field.key() != null && field.key().matches("[a-zA-Z][a-zA-Z0-9]{0,63}") && keys.add(field.key())
                        && field.control() != null && List.of("select", "number", "text", "date", "id", "ids").contains(field.control()),
                        "扩展资料类型的控件未适配或字段重复", 400);
                if (field.defaultValue() != null) { value(field, field.defaultValue()); }
            }
        }
        return Stream.concat(SEEDS.stream(), extra.stream()).toList();
    }

    static void validate(Entry entry, JSONObject parameters, boolean complete) {
        check(parameters != null, "缺少参数对象", 400);
        var fields = entry.fields().stream().collect(java.util.stream.Collectors.toMap(ConfigField::key, f -> f));
        for (Map.Entry<String, Object> parameter : parameters.entrySet()) {
            var field = fields.get(parameter.getKey());
            check(field != null, "配置字段未登记：" + parameter.getKey(), 400);
            if (parameter.getValue() != null) { value(field, parameter.getValue()); }
            else { check(!complete || !field.required(), "请填写" + field.label(), 400); }
        }
        if (!complete) { return; }
        for (var field : fields.values()) {
            check(!field.required() || parameters.get(field.key()) != null, "请填写" + field.label(), 400);
        }
        if ("BY_DATE".equals(parameters.getString("cycleLabel"))) {
            check(parameters.get("startDate") != null, "按日期标记时请选择开始日期", 400);
        }
        if ("RUBRIC".equals(parameters.getString("gradingMode"))) {
            check("PROVIDED".equals(parameters.getString("scoringRule")), "按评分细则批改须提供评分细则", 400);
        }
    }

    private static void value(ConfigField field, Object raw) {
        boolean accepted = switch (field.control()) {
            case "select" -> raw instanceof String && field.options() != null && field.options().contains(raw);
            case "number" -> validNumber(field, raw);
            case "text" -> raw instanceof String text && !text.isBlank() && field.maxLength() != null
                    && text.length() <= field.maxLength() && (!"exerciseTypeCode".equals(field.key()) || text.matches("[A-Z][A-Z0-9_]{0,63}"));
            case "date" -> raw instanceof String text && date(text);
            case "id" -> validId(raw);
            case "ids" -> raw instanceof List<?> ids && field.maxLength() != null && ids.size() <= field.maxLength()
                    && ids.stream().allMatch(TaskCenterConfigSchemas::validId) && ids.stream().distinct().count() == ids.size();
            default -> false;
        };
        check(accepted, "配置值无效：" + field.label(), 400);
    }

    private static boolean date(String text) {
        try { return text.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}") && LocalDate.parse(text).getYear() > 0; }
        catch (java.time.DateTimeException ex) { return false; }
    }

    private static boolean validNumber(ConfigField field, Object raw) {
        return (raw instanceof Integer || raw instanceof Long) && field.minimum() != null && field.maximum() != null
                && ((Number) raw).longValue() >= field.minimum() && ((Number) raw).longValue() <= field.maximum();
    }

    private static boolean validId(Object value) {
        return value instanceof String id && id.matches("[1-9][0-9]{0,18}")
                && (id.length() < 19 || id.compareTo(String.valueOf(Long.MAX_VALUE)) <= 0);
    }

    private static Entry core(String skill, String type, String label, List<ConfigField> fields) {
        return new Entry(skill, type, label, true, SUBJECTS, Stream.concat(SCOPE.stream(), fields.stream()).toList());
    }

    private static Entry legacy(String skill, String type, String label) { return new Entry(skill, type, label, false, SUBJECTS, List.of()); }
    private static ConfigField pick(String key, String label, boolean required, String defaultValue, String... options) {
        return new ConfigField(key, label, "select", required, defaultValue, List.of(options), null, null, null);
    }
    private static ConfigField field(String key, String label, String control, boolean required, String defaultValue, int max) {
        return new ConfigField(key, label, control, required, defaultValue, null, null, null, max);
    }
    private static ConfigField number(String key, String label, boolean required, Integer defaultValue, int min, int max) {
        return new ConfigField(key, label, "number", required, defaultValue, null, min, max, null);
    }
}
