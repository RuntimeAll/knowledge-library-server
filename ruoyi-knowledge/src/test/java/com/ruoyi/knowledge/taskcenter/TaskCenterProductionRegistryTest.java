package com.ruoyi.knowledge.taskcenter;

import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.common.exception.ServiceException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class TaskCenterProductionRegistryTest {
    @TempDir Path temp;

    @Test
    void limitedMappingIsOnlyEligibleForItsExactConfiguration() throws Exception {
        String digest = "a".repeat(64);
        var ref = new TaskCenterModels.ProductionCapability("practice-g4", "1", digest, digest, digest);
        var rule = JSONObject.of("grade", "G4", "term", "FIRST", "exerciseCount", 5,
                "questionsPerExercise", 12, "targetPageCount", 5);
        var outputs = List.of(
                new TaskCenterModels.ProductionOutput("student", "STUDENT", "PDF", null),
                new TaskCenterModels.ProductionOutput("teacher", "TEACHER", "PDF", "student"));
        var item = JSONObject.of("taskType", "PRACTICE", "subject", "MATH", "verified", true,
                "capabilityRef", ref, "parametersMatch", rule, "requiresEmptyTemplate", true, "deliverablesMatch", outputs);
        var file = temp.resolve("registry.json");
        Files.writeString(file, TaskCenterJson.canonical(JSONObject.of("schemaVersion", "task-production-registry/v1", "mappings", List.of(item))));
        var registry = TaskCenterProductionRegistry.load(file.toString());
        assertFalse(registry.ready("PRACTICE", "MATH"));
        assertEquals(1, registry.criteria("PRACTICE", "MATH").size());
        assertTrue(registry.criteria("PRACTICE", "SCIENCE").isEmpty());
        var parameters = new JSONObject(rule);
        parameters.put("subject", "MATH");
        var spec = JSONObject.of("taskType", "PRACTICE", "parameters", parameters,
                "deliverables", List.of(
                        JSONObject.of("key", "student", "role", "STUDENT", "format", "PDF"),
                        JSONObject.of("key", "teacher", "role", "TEACHER", "format", "PDF", "answerFor", "student")),
                "materialTemplateSelection", null);
        assertEquals(ref, registry.require(TaskCenterModels.Spec.fromJson(spec)));
        parameters.put("exerciseCount", 4);
        assertThrows(ServiceException.class, () -> registry.require(TaskCenterModels.Spec.fromJson(spec)));
        parameters.put("exerciseCount", 5);
        spec.put("materialTemplateSelection", JSONObject.of("templateId", "1", "policy", "LATEST_PUBLISHED"));
        assertThrows(ServiceException.class, () -> registry.require(TaskCenterModels.Spec.fromJson(spec)));
        spec.put("materialTemplateSelection", null);
        spec.put("deliverables", List.of(JSONObject.of("key", "student", "role", "STUDENT", "format", "PDF")));
        assertThrows(ServiceException.class, () -> registry.require(TaskCenterModels.Spec.fromJson(spec)));
    }
}
