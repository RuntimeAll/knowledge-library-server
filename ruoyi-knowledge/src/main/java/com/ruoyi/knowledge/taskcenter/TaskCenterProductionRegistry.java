package com.ruoyi.knowledge.taskcenter;

import com.alibaba.fastjson2.JSON;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.check;

/** The local, operator-approved registry records only mappings that passed the external runtime probe. */
final class TaskCenterProductionRegistry {
    private record Entry(String type, TaskCenterModels.ExecutionCriteria criteria, TaskCenterModels.ProductionCapability ref) { }
    private final List<Entry> capabilities;

    private TaskCenterProductionRegistry(List<Entry> capabilities) {
        this.capabilities = List.copyOf(capabilities);
    }

    static TaskCenterProductionRegistry load(String path) {
        if (path == null || path.isBlank()) { return new TaskCenterProductionRegistry(List.of()); }
        try {
            var input = Path.of(path);
            if (Files.size(input) > 256 * 1024) { throw new IllegalArgumentException("制作能力登记过大"); }
            var root = JSON.parseObject(Files.readString(input));
            if (root == null || !"task-production-registry/v1".equals(root.getString("schemaVersion"))) {
                throw new IllegalArgumentException("制作能力登记版本无效");
            }
            var entries = root.getJSONArray("mappings");
            if (entries == null || entries.size() > 100) { throw new IllegalArgumentException("制作能力登记列表无效"); }
            var capabilities = new ArrayList<Entry>();
            var seen = new HashSet<String>();
            for (int i = 0; i < entries.size(); i++) {
                var entry = entries.getJSONObject(i);
                if (!Boolean.TRUE.equals(entry.get("verified"))) { continue; }
                var type = entry.getString("taskType");
                var subject = entry.getString("subject");
                var ref = entry.getObject("capabilityRef", TaskCenterModels.ProductionCapability.class);
                var parameters = entry.getJSONObject("parametersMatch");
                Map<String, Object> matches = parameters == null ? Map.of() : checkedParameters(parameters);
                var keys = entry.getList("deliverableKeys", String.class);
                var outputs = entry.getList("deliverablesMatch", TaskCenterModels.ProductionOutput.class);
                if (type == null || !type.matches("[A-Z][A-Z0-9_]{0,31}") || subject == null
                        || !subject.matches("[A-Z][A-Z0-9_]{0,31}") || !valid(ref)
                        || keys != null && !validKeys(keys) || outputs != null && !validOutputs(outputs)) {
                    throw new IllegalArgumentException("制作能力登记字段无效");
                }
                var criteria = new TaskCenterModels.ExecutionCriteria(subject, matches,
                        Boolean.TRUE.equals(entry.get("requiresEmptyTemplate")), keys == null ? List.of() : List.copyOf(keys),
                        outputs == null ? List.of() : List.copyOf(outputs));
                boolean compatibility = TaskCenterCompatibility.MAPPING.equals(ref.mappingId());
                if (compatibility != "COMPAT".equals(type)
                        || compatibility && (!"ANY".equals(subject) || !matches.isEmpty()
                        || criteria.requiresEmptyTemplate() || !criteria.deliverableKeys().isEmpty()
                        || !criteria.deliverablesMatch().isEmpty())) {
                    throw new IllegalArgumentException("通用制作能力登记必须使用独立的 COMPAT/ANY 条目");
                }
                if (!seen.add(type + ":" + TaskCenterJson.hash(criteria))) {
                    throw new IllegalArgumentException("同一适用配置重复登记");
                }
                capabilities.add(new Entry(type, criteria, ref));
            }
            return new TaskCenterProductionRegistry(capabilities);
        } catch (IOException ex) {
            throw new IllegalStateException("无法读取本环境制作能力登记");
        }
    }

    List<TaskCenterModels.ExecutionCriteria> criteria(String type, String subject) {
        return capabilities.stream().filter(entry -> type.equals(entry.type())
                && (subject == null || subject.equals(entry.criteria().subject())))
                .map(Entry::criteria).toList();
    }

    boolean ready(String type, String subject) {
        return criteria(type, subject).stream().anyMatch(rule -> rule.parametersMatch().isEmpty()
                && !rule.requiresEmptyTemplate() && rule.deliverableKeys().isEmpty() && rule.deliverablesMatch().isEmpty());
    }

    TaskCenterModels.ProductionCapability compatibility() {
        return capabilities.stream().filter(entry -> "COMPAT".equals(entry.type()))
                .map(Entry::ref).findFirst().orElse(null);
    }

    TaskCenterModels.ProductionCapability require(TaskCenterModels.Spec spec) {
        var selected = specialized(spec);
        check(selected != null, "当前配置尚未验证实际制作能力，可保存草稿，暂不能发布", 409);
        return selected;
    }

    TaskCenterModels.ProductionCapability specialized(TaskCenterModels.Spec spec) {
        String subject = spec.parameters().getString("subject");
        var selected = capabilities.stream().filter(entry -> spec.taskType().equals(entry.type())
                && entry.criteria().subject().equals(subject) && matches(entry.criteria(), spec)).toList();
        check(selected.size() <= 1, "当前配置匹配了多个制作能力，请核对登记范围", 409);
        return selected.isEmpty() ? null : selected.get(0).ref();
    }

    private static boolean matches(TaskCenterModels.ExecutionCriteria criteria, TaskCenterModels.Spec spec) {
        if (criteria.requiresEmptyTemplate() && (spec.raw().get("materialTemplateSelection") != null
                || spec.raw().get("materialTemplateRef") != null || spec.layoutVersionId() != null)) { return false; }
        if (criteria.parametersMatch().entrySet().stream().anyMatch(entry -> !TaskCenterJson.canonical(entry.getValue())
                .equals(TaskCenterJson.canonical(spec.parameters().get(entry.getKey()))))) { return false; }
        var deliverables = spec.deliverables();
        if (!criteria.deliverableKeys().isEmpty() && (deliverables.size() != criteria.deliverableKeys().size()
                || !new HashSet<>(deliverables.stream().map(TaskCenterModels.Deliverable::key).toList())
                        .equals(new HashSet<>(criteria.deliverableKeys())))) { return false; }
        if (criteria.deliverablesMatch().isEmpty()) { return true; }
        var actual = deliverables.stream().map(d -> new TaskCenterModels.ProductionOutput(d.key(), d.role(), d.format(), d.answerFor())).toList();
        return actual.size() == criteria.deliverablesMatch().size() && new HashSet<>(actual).equals(new HashSet<>(criteria.deliverablesMatch()));
    }

    private static Map<String, Object> checkedParameters(Map<String, Object> values) {
        if (values.size() > 40 || values.entrySet().stream().anyMatch(entry -> !entry.getKey().matches("[A-Za-z][A-Za-z0-9_]{0,63}")
                || !(entry.getValue() instanceof String || entry.getValue() instanceof Number || entry.getValue() instanceof Boolean))) {
            throw new IllegalArgumentException("制作能力参数谓词无效");
        }
        TaskCenterJson.canonical(values);
        return Map.copyOf(values);
    }

    private static boolean validKeys(List<String> keys) {
        return keys.size() <= 20 && keys.stream().allMatch(TaskCenterProductionRegistry::identifier)
                && keys.stream().distinct().count() == keys.size();
    }

    private static boolean validOutputs(List<TaskCenterModels.ProductionOutput> outputs) {
        return outputs.size() <= 20 && outputs.stream().allMatch(item -> item != null && identifier(item.key())
                && identifier(item.role()) && identifier(item.format()) && (item.answerFor() == null || identifier(item.answerFor())))
                && outputs.stream().map(TaskCenterModels.ProductionOutput::key).distinct().count() == outputs.size();
    }

    private static boolean identifier(String value) { return value != null && value.matches("[A-Za-z0-9_.:-]{1,128}"); }

    static boolean valid(TaskCenterModels.ProductionCapability ref) {
        return ref != null && identifier(ref.mappingId())
                && ref.mappingVersion() != null && ref.mappingVersion().matches("[A-Za-z0-9_.:-]{1,32}")
                && digest(ref.mappingHash()) && digest(ref.bundleManifestHash()) && digest(ref.toolPolicyHash());
    }

    private static boolean digest(String value) { return value != null && value.matches("[a-f0-9]{64}"); }
}
