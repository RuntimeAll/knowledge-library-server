package com.ruoyi.knowledge.clientpreference;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.common.utils.SecurityUtils;
import com.ruoyi.knowledge.clientpreference.WorkspacePreferenceModels.*;
import com.ruoyi.knowledge.clientpreference.mapper.ClientPreferenceMapper;
import com.ruoyi.knowledge.service.impl.KnowledgeDictionary;
import com.ruoyi.knowledge.service.impl.TextbookOptions;
import com.ruoyi.knowledge.taskcenter.TaskCenterCatalog;
import com.ruoyi.knowledge.taskcenter.TaskCenterJson;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.check;

@Service
public class WorkspacePreferenceService {
    private static final String SCHEMA = "web-workspace-preferences/v1";
    private final ClientPreferenceMapper mapper;
    private final KnowledgeDictionary dictionary;
    private final TaskCenterCatalog catalog;

    public WorkspacePreferenceService(ClientPreferenceMapper mapper, KnowledgeDictionary dictionary, TaskCenterCatalog catalog) {
        this.mapper = mapper;
        this.dictionary = dictionary;
        this.catalog = catalog;
    }

    public View get() { return view(mapper.get(SecurityUtils.getUserId())); }

    @Transactional
    public View update(Update request) {
        long expected = TaskCenterJson.number(request.expectedRowVersion());
        check(expected >= 0, "偏好版本无效", 400);
        var normalized = normalize(request.preferences());
        var json = TaskCenterJson.canonical(normalized);
        check(json.getBytes(StandardCharsets.UTF_8).length <= 65536, "个人偏好不能超过64KiB", 400);
        long owner = SecurityUtils.getUserId();
        mapper.ensure(owner);
        var old = mapper.lock(owner);
        if (expected <= old.rowVersion && json.equals(TaskCenterJson.canonical(value(old)))) { return view(old); }
        check(old.rowVersion == expected, "个人偏好已变化，请刷新后保存", 409);
        var next = new ClientPreferenceModels.Row();
        next.userId = owner;
        next.rowVersion = expected + 1;
        next.updatedAt = System.currentTimeMillis();
        next.subject = normalized.primarySubject();
        if (next.subject != null) {
            var scope = normalized.scopesBySubject().get(next.subject);
            next.textbookVersion = scope.textbookVersion();
            next.grade = scope.grade();
            next.term = scope.term();
        }
        next.workspacePreferencesJson = json;
        check(mapper.updateWorkspace(next, expected) == 1, "个人偏好已变化，请刷新后保存", 409);
        return view(next);
    }

    private View view(ClientPreferenceModels.Row row) {
        return row == null ? new View(value(null), "0", 0)
                : new View(value(row), Long.toString(row.rowVersion), row.updatedAt);
    }

    private Preferences value(ClientPreferenceModels.Row row) {
        var order = catalog.list(null).stream().map(s -> s.taskType()).toList();
        if (row != null && row.workspacePreferencesJson != null) {
            var saved = JSON.parseObject(row.workspacePreferencesJson, Preferences.class);
            var current = new java.util.LinkedHashSet<>(saved.typeOrder());
            current.addAll(order);
            return new Preferences(SCHEMA, saved.subjects(), saved.primarySubject(), saved.scopesBySubject(),
                    saved.outputDefaults(), saved.recognitionPreferences(), saved.quickTypeCount(), saved.frequentTypes(),
                    List.copyOf(current), saved.typeDefaults(), saved.namedPresets());
        }
        String subject = row == null ? null : row.subject;
        var scopes = subject == null ? Map.<String, Scope>of()
                : Map.of(subject, new Scope(row.textbookVersion, row.grade, row.term));
        var frequent = catalog.list(null).stream().filter(s -> s.core()).map(s -> s.taskType()).toList();
        return new Preferences(SCHEMA, subject == null ? List.of() : List.of(subject), subject, scopes,
                new OutputDefaults(true), new Recognition("ALL_COMPATIBLE", "MANUAL_CONFIRM"), 5, frequent, order, Map.of(), List.of());
    }

    private Preferences normalize(Preferences input) {
        check(input != null && SCHEMA.equals(input.schemaVersion()), "个人偏好版本不支持", 400);
        var subjects = strings(input.subjects(), 20, "学科");
        for (String subject : subjects) { dictionary.validate("kb_subject", subject, "学科"); }
        check(subjects.isEmpty() ? input.primarySubject() == null : subjects.contains(input.primarySubject()), "主学科应来自所选学科", 400);
        var scopes = scopes(subjects, input.scopesBySubject());
        check(input.outputDefaults() != null && input.recognitionPreferences() != null
                && "MANUAL_CONFIRM".equals(input.recognitionPreferences().confirmation())
                && List.of("ALL_COMPATIBLE", "FREQUENT_FIRST").contains(Objects.toString(input.recognitionPreferences().scope(), "")),
                "识别及交付设置无效", 400);
        check(input.quickTypeCount() >= 3 && input.quickTypeCount() <= 5, "常用入口数量须为3、4或5", 400);
        var order = new java.util.LinkedHashSet<>(types(input.typeOrder()));
        catalog.list(null).forEach(type -> order.add(type.taskType()));
        var frequent = types(input.frequentTypes());
        check(order.containsAll(frequent), "常用资料类型未在排序中", 400);
        var defaults = new LinkedHashMap<String, Config>();
        if (input.typeDefaults() != null) {
            check(input.typeDefaults().size() <= 60, "常用配置数量过多", 400);
            input.typeDefaults().forEach((type, config) -> defaults.put(type, config(type, config, null)));
        }
        var presets = presets(input.namedPresets());
        return new Preferences(SCHEMA, subjects, input.primarySubject(), scopes, input.outputDefaults(), input.recognitionPreferences(),
                input.quickTypeCount(), frequent, List.copyOf(order), defaults, presets);
    }

    private Map<String, Scope> scopes(List<String> subjects, Map<String, Scope> supplied) {
        check(supplied != null && subjects.containsAll(supplied.keySet()), "只可保存已选学科的教材范围", 400);
        var scopes = new LinkedHashMap<String, Scope>();
        for (String subject : subjects) {
            var scope = supplied.get(subject);
            if (scope == null) { scopes.put(subject, new Scope(null, null, null)); continue; }
            var textbook = TextbookOptions.normalizeVersion(scope.textbookVersion());
            check(textbook == null || textbook.length() <= 40, "教材版本最多40字", 400);
            TextbookOptions.validate(scope.grade(), scope.term());
            scopes.put(subject, new Scope(textbook, scope.grade(), scope.term()));
        }
        return scopes;
    }

    private List<Preset> presets(List<Preset> supplied) {
        if (supplied == null) { return List.of(); }
        check(supplied.size() <= 50, "个人预设最多50条", 400);
        var ids = new java.util.HashSet<String>();
        return supplied.stream().map(p -> {
            check(p != null && p.id() != null && p.id().matches("[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}")
                    && ids.add(p.id()) && p.name() != null && !p.name().isBlank() && p.name().trim().length() <= 40
                    && p.configSchemaVersion() != null, "个人预设标识或名称无效", 400);
            return new Preset(p.id(), p.name().trim(), p.taskType(), p.configSchemaVersion(),
                    config(p.taskType(), p.config(), p.configSchemaVersion()));
        }).toList();
    }

    private Config config(String type, Config config, String version) {
        check(config != null && catalog.registered(type), "常用配置资料类型未登记", 400);
        check(version == null || config.configSchemaVersion() == null || version.equals(config.configSchemaVersion()), "预设配置版本冲突", 400);
        String actual = version == null ? config.configSchemaVersion() : version;
        catalog.validateDefaults(type, actual, config.parameters());
        var template = config.materialTemplateSelection();
        if (template != null) {
            check("LATEST_PUBLISHED".equals(template.policy()) && template.templateId() != null
                    && template.templateId().matches("[1-9][0-9]{0,18}")
                    && TaskCenterJson.number(template.templateId()) > 0, "常用配置只能选择资料模板目录", 400);
        }
        if (config.answerMode() != null) {
            check(List.of("PRACTICE", "VARIANT", "ERROR_COLLECTION").contains(type)
                    && List.of("STUDENT_ONLY", "INLINE", "SEPARATE").contains(config.answerMode()), "该资料类型不支持所选答案方式", 400);
        }
        return new Config(actual, config.parameters(), template, config.answerMode());
    }

    private List<String> types(List<String> values) {
        var result = strings(values, 60, "资料类型");
        check(result.stream().allMatch(catalog::registered), "资料类型未登记", 400);
        return result;
    }

    private List<String> strings(List<String> values, int max, String label) {
        check(values != null && values.size() <= max && values.stream().allMatch(s -> s != null && !s.isBlank() && s.length() <= 40)
                && values.stream().distinct().count() == values.size(), label + "无效或重复", 400);
        return List.copyOf(values);
    }

    static String mergeLegacy(String previous, ClientPreferenceModels.Row next) {
        if (previous == null) { return null; }
        var json = JSONObject.parseObject(previous);
        var subjects = json.getList("subjects", String.class);
        var scopes = json.getJSONObject("scopesBySubject");
        if (next.subject == null) { subjects.clear(); scopes.clear(); }
        else {
            if (!subjects.contains(next.subject)) { subjects.add(next.subject); }
            scopes.put(next.subject, JSONObject.of("textbookVersion", next.textbookVersion, "grade", next.grade, "term", next.term));
        }
        json.put("subjects", subjects);
        json.put("primarySubject", next.subject);
        json.put("scopesBySubject", scopes);
        return TaskCenterJson.canonical(json);
    }
}
