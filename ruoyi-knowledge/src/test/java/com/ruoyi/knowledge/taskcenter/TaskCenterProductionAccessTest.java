package com.ruoyi.knowledge.taskcenter;

import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.common.core.domain.entity.SysUser;
import com.ruoyi.common.core.domain.model.LoginUser;
import com.ruoyi.common.exception.ServiceException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import static org.junit.jupiter.api.Assertions.*;

class TaskCenterProductionAccessTest {
    private final TaskCenterCatalog catalog = new TaskCenterCatalog();
    private final TaskCenterValidation validation = new TaskCenterValidation(null, catalog, null, null);
    private final TaskCenterModels.ProductionCapability ref = new TaskCenterModels.ProductionCapability(
            "practice-g4", "1", "a".repeat(64), "b".repeat(64), "c".repeat(64));
    @TempDir Path temp;

    @BeforeEach
    void configureRegistry() throws Exception {
        var file = temp.resolve("registry.json");
        var mapping = JSONObject.of("taskType", "PRACTICE", "subject", "MATH", "verified", true, "capabilityRef", ref);
        Files.writeString(file, TaskCenterJson.canonical(JSONObject.of("schemaVersion", "task-production-registry/v1", "mappings", List.of(mapping))));
        catalog.configureProduction(file.toString());
    }

    @AfterEach
    void clearLogin() { SecurityContextHolder.clearContext(); }

    @Test
    void exactAcceptanceAccountSeesAndFreezesTheRegistry() {
        catalog.configureAcceptanceOwner("130");
        login(130, "admin-test");

        assertTrue(practice().executionReady());
        assertEquals(1, practice().executionCriteria().size());
        assertEquals(ref, validation.publish(modernSpec(), "admin-test").raw()
                .getObject("productionCapabilityRef", TaskCenterModels.ProductionCapability.class));
    }

    @Test
    void otherAccountsKeepConfigurationButCannotSeeOrFreezeNewReadiness() {
        catalog.configureAcceptanceOwner("130");
        for (var user : List.of(new Account(131, "admin-test"), new Account(130, "renamed-test"),
                new Account(131, "admin-test-2"), new Account(7, "formal-owner"))) {
            login(user.id(), user.name());
            assertFalse(practice().executionReady());
            assertTrue(practice().executionCriteria().isEmpty());
            var schema = catalog.schema("practice", "1", "MATH");
            assertFalse(schema.fields().isEmpty());
            assertFalse(schema.skill().executionReady());
            assertTrue(schema.skill().executionCriteria().isEmpty());
            assertEquals(409, assertThrows(ServiceException.class, () -> validation.publish(modernSpec(), user.name())).getCode());
        }
        clearLogin();
        assertFalse(practice().executionReady());
        assertTrue(practice().executionCriteria().isEmpty());
    }

    @Test
    void existingLegacyAndAdhocPublishKeepTheirProtocol() {
        catalog.configureAcceptanceOwner("130");
        login(7, "formal-owner");
        var legacy = modernSpec().raw();
        legacy.remove("configSchemaVersion");
        legacy.remove("materialTemplateSelection");
        assertSame(legacy, validation.publish(TaskCenterModels.Spec.fromJson(legacy), "formal-owner").raw());
        assertFalse(legacy.containsKey("productionCapabilityRef"));
        var adhoc = JSONObject.of("type", "adhoc", "taskType", "ADHOC", "parameters", new JSONObject(),
                "deliverables", List.of(JSONObject.of("key", "report", "kind", "DOCUMENT", "role", "REPORT", "format", "TEXT")));
        assertTrue(catalog.schema("generic", null, null).skill().executionReady());
        assertSame(adhoc, validation.publish(TaskCenterModels.Spec.fromJson(adhoc), "formal-owner").raw());
    }

    @Test
    void withoutAcceptanceConfigurationExistingRegistryBehaviorIsUnchanged() {
        catalog.configureWorkerOwner("formal-owner");
        login(7, "formal-owner");
        assertTrue(practice().executionReady());
        assertEquals(ref, catalog.freeze(modernSpec()));
    }

    @Test
    void withoutAcceptanceConfigurationAnonymousAndUnboundUsersCannotFreeze() {
        clearLogin();
        assertRegistryUnavailable();
        login(7, "formal-owner");
        assertRegistryUnavailable();
        catalog.configureWorkerOwner("formal-owner");
        login(8, "other-owner");
        assertRegistryUnavailable();
    }

    private void assertRegistryUnavailable() {
        assertFalse(practice().executionReady());
        assertTrue(practice().executionCriteria().isEmpty());
        assertEquals(409, assertThrows(ServiceException.class, () -> catalog.freeze(modernSpec())).getCode());
    }

    private TaskCenterModels.Skill practice() {
        return catalog.list(null, "MATH").stream().filter(s -> "PRACTICE".equals(s.taskType())).findFirst().orElseThrow();
    }

    private static TaskCenterModels.Spec modernSpec() {
        return TaskCenterModels.Spec.fromJson(JSONObject.of("type", "skill", "taskType", "PRACTICE",
                "skillRef", JSONObject.of("skillId", "practice", "skillVersion", "1"), "title", "四上简便运算",
                "requirements", "5页，每页12小题", "configSchemaVersion", "task-config/PRACTICE/1",
                "materialTemplateSelection", null, "parameters", JSONObject.of("subject", "MATH", "exerciseTypeCode", "STANDARD",
                        "grade", "G4", "term", "FIRST", "exerciseCount", 5, "questionsPerExercise", 12,
                        "difficulty", "保持难度", "purpose", "FOCUSED", "cycleLabel", "BY_SEQUENCE"),
                "deliverables", List.of(JSONObject.of("key", "student", "kind", "DOCUMENT", "role", "STUDENT", "format", "PDF"))));
    }

    private static void login(long id, String name) {
        var user = new SysUser(id);
        user.setUserName(name);
        var login = new LoginUser(id, 1L, user, Set.of("knowledge:client:query", "knowledge:client:submit"));
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(login, null, List.of()));
    }

    private record Account(long id, String name) { }
}
