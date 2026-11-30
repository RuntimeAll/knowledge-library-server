package com.ruoyi.knowledge.clientpreference;

import com.alibaba.fastjson2.JSONObject;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.Map;

public final class WorkspacePreferenceModels {
    private WorkspacePreferenceModels() { }

    public record Scope(String textbookVersion, String grade, String term) { }
    public record OutputDefaults(boolean includeTeacherVersion) { }
    public record Recognition(String scope, String confirmation) { }
    public record TemplateSelection(String templateId, String policy) { }
    public record Config(String configSchemaVersion, JSONObject parameters, TemplateSelection materialTemplateSelection,
            String answerMode) { }
    public record Preset(String id, String name, String taskType, String configSchemaVersion, Config config) { }
    public record Preferences(String schemaVersion, List<String> subjects, String primarySubject, Map<String, Scope> scopesBySubject,
            OutputDefaults outputDefaults, Recognition recognitionPreferences, int quickTypeCount, List<String> frequentTypes,
            List<String> typeOrder, Map<String, Config> typeDefaults, List<Preset> namedPresets) { }
    public record View(Preferences preferences, String rowVersion, long updatedAt) { }
    public record Update(@NotBlank String expectedRowVersion, @Valid @NotNull Preferences preferences) { }
}
