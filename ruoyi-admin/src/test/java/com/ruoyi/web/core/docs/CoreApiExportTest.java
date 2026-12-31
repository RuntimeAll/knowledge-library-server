package com.ruoyi.web.core.docs;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ruoyi.common.core.domain.entity.SysUser;
import com.ruoyi.common.core.domain.model.LoginUser;
import com.ruoyi.framework.web.service.TokenService;
import com.ruoyi.knowledge.domain.KbQuestion;
import com.ruoyi.knowledge.importing.IKbImportService;
import com.ruoyi.knowledge.importing.KbImportServiceImpl;
import com.ruoyi.knowledge.importing.QuestionIntakeService;
import com.ruoyi.knowledge.importing.domain.KbImportBatch;
import com.ruoyi.knowledge.importing.mapper.KbImportMapper;
import com.ruoyi.knowledge.storage.IKbAssetService;
import com.ruoyi.knowledge.storage.ObjectStorage;
import com.ruoyi.knowledge.storage.domain.KbAsset;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import com.ruoyi.knowledge.service.IKbQuestionService;
import jakarta.servlet.Filter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.filter.ForwardedHeaderFilter;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

@SpringBootTest(classes = IsolatedApiApplication.class, properties = {
    "spring.config.location=optional:classpath:/api-docs-test-missing.yml",
    "springdoc.enable-default-api-docs=false", "springdoc.api-docs.version=OPENAPI_3_1",
    "springdoc.use-fqn=true", "springdoc.swagger-ui.disable-swagger-default-url=true",
    "springdoc.swagger-ui.persist-authorization=false", "springdoc.swagger-ui.deep-linking=true", "springdoc.swagger-ui.query-config-enabled=false",
    "springdoc.swagger-ui.validator-url=", "springdoc.swagger-ui.try-it-out-enabled=false",
    "knowledge.task-center.enabled=true",
    "logging.config=classpath:logback-test.xml", "logging.level.root=WARN", "spring.main.banner-mode=off"
})
class CoreApiExportTest {
    @Autowired private WebApplicationContext context;
    @Autowired private TokenService tokens;
    @Autowired private IKbQuestionService questions;
    @Autowired private com.ruoyi.knowledge.service.IKbCatalogService regions;
    @Autowired private com.ruoyi.knowledge.service.IKbAgentIngestionService ingestion;
    @Autowired private com.ruoyi.knowledge.importing.IKbRecordImportService imports;
    @Autowired private com.ruoyi.knowledge.storage.IKbAssetService assets;
    @Autowired private com.ruoyi.knowledge.exporting.IKbExportService exports;
    @Autowired private com.ruoyi.knowledge.taskcenter.TaskCenterInputService taskInputs;
    @Autowired private com.ruoyi.knowledge.taskcenter.TaskCenterTeachingArchiveService teachingArchive;
    private MockMvc mvc;
    private final ObjectMapper json = new ObjectMapper();

    @BeforeEach
    void setup() {
        reset(tokens, questions, regions, ingestion, imports, assets, exports, taskInputs, teachingArchive);
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(new ForwardedHeaderFilter(),
                context.getBean("springSecurityFilterChain", Filter.class)).build();
    }

    @Test
    void publishesOnlyRegisteredCoreAndExportsSameBuild() throws Exception {
        String document = mvc.perform(get("/v3/api-docs/core")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode spec = json.readTree(document);
        assertUniqueOperationParameters(spec);
        assertBooleanQueryParameters(spec, true);
        assertTrue(spec.path("openapi").asText().startsWith("3.1."));
        assertEquals("知识库核心接口", spec.at("/info/title").asText());
        assertEquals("../../", spec.at("/servers/0/url").asText());
        assertEquals("bearer", spec.at("/components/securitySchemes/bearerAuth/scheme").asText());
        List<Map<String, Object>> observed = observed();
        Set<String> selected = new java.util.TreeSet<>();
        observed.stream().filter(item -> Boolean.TRUE.equals(item.get("core")))
                .forEach(item -> selected.add(item.get("method") + " " + item.get("path")));
        Set<String> published = new java.util.TreeSet<>();
        Set<String> ids = new java.util.HashSet<>();
        spec.path("paths").properties().forEach(path -> path.getValue().properties().forEach(method -> {
            published.add(method.getKey().toUpperCase() + " " + path.getKey());
            assertTrue(ids.add(method.getValue().path("operationId").asText()));
            for (String key : List.of("x-kb-group", "x-kb-action", "x-kb-prd-refs", "x-kb-contract-refs",
                    "x-kb-responsibility", "x-kb-permission-rule", "x-kb-invocation-rules", "x-kb-business-errors")) {
                assertTrue(method.getValue().has(key), key);
            }
        }));
        assertEquals(expectedCorePaths(), selected);
        assertEquals(29, selected.size());
        assertEquals(selected, published);
        assertFalse(document.contains("uploadToken"));
        assertFalse(document.contains("claimToken"));
        assertFalse(document.contains("/pipeline/"));
        assertFalse(document.contains("/approve"));
        assertFalse(document.contains("/internal-contract-fixture"));
        assertFalse(document.contains("/xhs-feedback"));
        assertFalse(document.contains("/catalog-continuity/"));
        Path root = projectRoot();
        String digest = sourceDigest(root);
        Path output = root.resolve(".runtime/work/prd-009");
        Files.createDirectories(output);
        Files.writeString(output.resolve("backend-openapi.json"), json.writerWithDefaultPrettyPrinter().writeValueAsString(spec) + "\n");
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("serviceId", "knowledge");
        envelope.put("sourceKind", "registered-mappings");
        envelope.put("sourceDigest", digest);
        envelope.put("specSha256", sha(Files.readAllBytes(output.resolve("backend-openapi.json"))));
        envelope.put("coverage", List.of("com.ruoyi.web.controller.knowledge.*", "SysDictDataController"));
        envelope.put("operations", observed);
        Files.writeString(output.resolve("backend-observed.json"), json.writerWithDefaultPrettyPrinter().writeValueAsString(envelope) + "\n");
        assertEquals(digest, sourceDigest(root), "Source changed while exporting");
    }

    @Test
    void exportsExplicitInternalContractsWithoutPublishingRoute() throws Exception {
        var mapping = context.getBean("requestMappingHandlerMapping", RequestMappingHandlerMapping.class);
        var documentation = new CoreApiDocumentation(new CoreApiContracts(), false);
        var spec = new io.swagger.v3.oas.models.OpenAPI().openapi("3.1.0")
                .info(new io.swagger.v3.oas.models.info.Info().title("知识库内部接口").version("PRD-010"))
                .components(new io.swagger.v3.oas.models.Components().addSecuritySchemes("bearerAuth",
                        new io.swagger.v3.oas.models.security.SecurityScheme()
                                .type(io.swagger.v3.oas.models.security.SecurityScheme.Type.HTTP).scheme("bearer")))
                .paths(new io.swagger.v3.oas.models.Paths());
        Set<String> exported = new java.util.TreeSet<>();
        for (var entry : mapping.getHandlerMethods().entrySet()) {
            var handler = entry.getValue();
            if (!handler.getBeanType().getName().startsWith("com.ruoyi.web.controller.")) { continue; }
            CoreApi marker = handler.getMethodAnnotation(CoreApi.class);
            if (marker == null || marker.published()) { continue; }
            for (var method : entry.getKey().getMethodsCondition().getMethods()) {
                for (String path : entry.getKey().getPatternValues()) {
                    var operation = documentation.customize(new io.swagger.v3.oas.models.Operation(), handler);
                    spec.getPaths().computeIfAbsent(path, ignored -> new io.swagger.v3.oas.models.PathItem())
                            .operation(io.swagger.v3.oas.models.PathItem.HttpMethod.valueOf(method.name()), operation);
                    assertTrue(exported.add(method.name() + " " + path));
                }
            }
        }
        documentation.customise(spec);
        List<Map<String, Object>> observed = observed();
        Set<String> selected = new java.util.TreeSet<>();
        observed.stream().filter(item -> Boolean.FALSE.equals(item.get("core")) && item.containsKey("operationId"))
                .forEach(item -> selected.add(item.get("method") + " " + item.get("path")));
        assertEquals(selected, exported);
        var prd102 = Set.of(
                "GET /knowledge/task-center/workspace-threads",
                "GET /knowledge/task-center/workspace-threads/{rootTaskId}/rounds",
                "GET /knowledge/task-center/workspace-preferences",
                "PUT /knowledge/task-center/workspace-preferences",
                "POST /knowledge/task-center/tasks/{id}/withdraw",
                "POST /knowledge/task-center/product-reference-tasks",
                "POST /knowledge/task-center/executions/{id}/reference-resources/{referenceId}/content",
                "POST /knowledge/task-center/executions/{id}/agent-checkpoints",
                "POST /knowledge/task-center/executions/{id}/input-requests",
                "POST /knowledge/task-center/tasks/{id}/input-answers",
                "GET /knowledge/product-library/{id}/versions",
                "GET /knowledge/product-library/{id}/versions/{versionId}/origins",
                "POST /knowledge/agent/product-composition",
                "POST /knowledge/task-center/executions/{id}/teaching-archive",
                "GET /knowledge/agent/product-composition/by-key",
                "GET /knowledge/import/by-key");
        assertTrue(exported.containsAll(prd102));
        var followupRoutes = Set.of("GET /knowledge/task-center/drafts/{id}/message-operations/{operationKey}",
                "POST /knowledge/question/granularity-exceptions/manual",
                "POST /knowledge/task-center/executions/{id}/technical-retry");
        assertTrue(exported.containsAll(followupRoutes));
        var expedited = Set.of("GET /knowledge/publications/{id}/material-link", "POST /knowledge/publications/{id}/material-link",
                "POST /knowledge/publications/{id}/material-link/revoke", "GET /public/publications/material-links/{id}/{operationId}/{token}",
                "GET /public/publications/material-links/{id}/{operationId}/{token}/view",
                "GET /public/publications/material-links/{id}/{operationId}/{token}/materials",
                "GET /public/publications/material-links/{id}/{operationId}/{token}/assets/{assetId}");
        assertTrue(exported.containsAll(expedited));
        var xhsFeedbackRoutes = Set.of("POST /knowledge/publications/{id}/xhs-feedback",
                "GET /knowledge/publications/{id}/xhs-feedback/{batchKey}");
        assertTrue(exported.containsAll(xhsFeedbackRoutes));
        var continuityRoutes = Set.of("POST /knowledge/publications/{id}/catalog-continuity/baseline",
                "POST /knowledge/publications/{id}/catalog-continuity/confirm");
        assertTrue(exported.containsAll(continuityRoutes));
        var catalogueFollowups = Set.of("GET /knowledge/experiences/{id}/archived-sample", "PUT /knowledge/outline/coverage",
                "GET /knowledge/product-library/{id}/versions/{versionId}/cover",
                "GET /knowledge/experiences/{id}/products",
                "GET /knowledge/experiences/{id}/products/{productId}",
                "PUT /knowledge/experiences/{id}/products/{productId}",
                "DELETE /knowledge/product/{id}/from-library");
        assertTrue(exported.containsAll(catalogueFollowups));
        var personalRoutes = Set.of(
                "DELETE /knowledge/personal-question/favorites/{publicId}",
                "DELETE /knowledge/personal-question/{copyId}",
                "GET /knowledge/personal-question/by-ids",
                "GET /knowledge/personal-question/favorites",
                "GET /knowledge/personal-question/favorites/status",
                "GET /knowledge/personal-question/intake",
                "GET /knowledge/personal-question/intake/originals",
                "POST /knowledge/personal-question/intake/merge",
                "GET /knowledge/personal-question/layout",
                "GET /knowledge/personal-question/list",
                "GET /knowledge/personal-question/{copyId}",
                "GET /knowledge/personal-question/{id}/teaching",
                "POST /knowledge/personal-question/{id}/teaching",
                "GET /knowledge/personal-question/{copyId}/assets/{assetId}",
                "PATCH /knowledge/personal-question/{copyId}",
                "POST /knowledge/personal-question/copy/{publicId}",
                "POST /knowledge/personal-question/intake",
                "POST /knowledge/personal-question/layout",
                "PUT /knowledge/personal-question/favorites/{publicId}",
                "PUT /knowledge/personal-question/{copyId}");
        assertTrue(exported.containsAll(personalRoutes));
        assertTrue(exported.contains("GET /knowledge/question/textbook-directory"));
        var intakeRoutes = Set.of("POST /knowledge/import/intake", "GET /knowledge/import/intake/environment",
                "GET /knowledge/import/intake/source/{sourceId}/preflight", "GET /knowledge/import/intake/{batchId}");
        assertTrue(exported.containsAll(intakeRoutes));
        var automaticReviewRoutes = Set.of("POST /knowledge/question/auto-approve-batch",
                "POST /knowledge/question/approved-revision");
        assertTrue(exported.containsAll(automaticReviewRoutes));
        var frozenRosterRoutes = Set.of("POST /knowledge/publications/{id}/freeze-roster");
        assertTrue(exported.containsAll(frozenRosterRoutes));
        var deliveryRoutes = Set.of("GET /knowledge/product/{id}/delivery",
                "POST /knowledge/product/{id}/delivery-evidence");
        assertTrue(exported.containsAll(deliveryRoutes));
        var personalLibraryRoutes = Set.of(
                "POST /knowledge/personal-library/bootstrap",
                "POST /knowledge/personal-library/bundles",
                "GET /knowledge/personal-library/inbox",
                "POST /knowledge/personal-library/inbox",
                "GET /knowledge/personal-library/inbox/{deliveryId}/files/{slot}",
                "POST /knowledge/personal-library/inbox/{deliveryId}/actions",
                "GET /knowledge/personal-library/retention",
                "POST /knowledge/personal-library/retention",
                "GET /knowledge/personal-library/manifest",
                "GET /knowledge/personal-library/changes",
                "GET /knowledge/personal-library/trash",
                "GET /knowledge/personal-library/usage",
                "GET /knowledge/personal-library/outlines",
                "GET /knowledge/personal-library/shelf",
                "POST /knowledge/personal-library/operations",
                "POST /knowledge/personal-library/items",
                "POST /knowledge/personal-library/items/{itemId}/editions",
                "POST /knowledge/personal-library/items/copy",
                "POST /knowledge/personal-library/editions/{edition}/answers",
                "POST /knowledge/personal-library/editions/{edition}/companion",
                "POST /knowledge/personal-library/items/from-product",
                "POST /knowledge/personal-library/drafts",
                "POST /knowledge/personal-library/drafts/{id}/revisions",
                "GET /knowledge/personal-library/drafts/{id}/revisions/{rev}",
                "PUT /knowledge/personal-library/drafts/{id}/revisions/{rev}/preview",
                "POST /knowledge/personal-library/uploads",
                "PUT /knowledge/personal-library/uploads/{id}/parts/{n}",
                "POST /knowledge/personal-library/uploads/{id}/complete",
                "GET /knowledge/personal-library/files/{blob}",
                "GET /knowledge/personal-library/editions/{edition}/files/{slot}");
        assertTrue(exported.containsAll(personalLibraryRoutes));
        assertTrue(exported.contains("GET /knowledge/reports/period"));
        var coursewareRoutes = Set.of("GET /public/courseware/list","GET /public/courseware/{workId}",
                "GET /public/courseware/{workId}/file","GET /public/courseware/{workId}/cover","GET /public/courseware/legacy/**",
                "GET /knowledge/courseware/list","POST /knowledge/courseware/upload","POST /knowledge/courseware/update",
                "POST /knowledge/courseware/folder");
        assertTrue(exported.containsAll(coursewareRoutes));
        var teacherGradingAndStudentRoutes = Set.of(
                "GET /knowledge/personal-student/list",
                "GET /knowledge/personal-student/{studentId}",
                "POST /knowledge/personal-student",
                "PUT /knowledge/personal-student/{studentId}",
                "PUT /knowledge/personal-student/{studentId}/archive",
                "GET /knowledge/teacher-grading/list",
                "GET /knowledge/teacher-grading/{id}",
                "GET /knowledge/teacher-grading/sources",
                "GET /knowledge/teacher-grading/summary",
                "POST /knowledge/teacher-grading");
        assertTrue(exported.containsAll(teacherGradingAndStudentRoutes));
        assertEquals(149 + coursewareRoutes.size() + teacherGradingAndStudentRoutes.size() + personalLibraryRoutes.size() + prd102.size() + followupRoutes.size() + expedited.size() + xhsFeedbackRoutes.size() + continuityRoutes.size()
                        + catalogueFollowups.size() + personalRoutes.size() + 1 + intakeRoutes.size()
                        + automaticReviewRoutes.size() + frozenRosterRoutes.size() + deliveryRoutes.size() + 1,
                exported.size());
        assertEquals(36 + java.util.stream.Stream.concat(prd102.stream(), followupRoutes.stream())
                        .filter(route -> route.contains("/task-center/")).count(),
                exported.stream().filter(route -> route.contains("/task-center/")).count());
        assertTrue(exported.contains("POST /knowledge/client/tasks"));
        assertTrue(exported.contains("POST /knowledge/client/executions/claim"));
        assertTrue(exported.contains("GET /knowledge/experience-versions/options"));
        assertEquals(27 + xhsFeedbackRoutes.size() + continuityRoutes.size() + frozenRosterRoutes.size(),
                exported.stream().filter(route -> route.contains("/publications") || route.equals("GET /p/{shareCode}")).count());
        assertTrue(exported.contains("POST /knowledge/question/{id}/approve"));
        assertFalse(exported.contains("GET /knowledge/question/list"));
        Path root = projectRoot();
        String digest = sourceDigest(root);
        Path output = root.resolve(".runtime/work/prd-010");
        Files.createDirectories(output);
        Path specification = output.resolve("backend-internal-openapi.json");
        Files.writeString(specification, io.swagger.v3.core.util.Json31.pretty(spec) + "\n");
        JsonNode exportedSpec = json.readTree(Files.readString(specification));
        JsonNode library = exportedSpec.path("paths").path("/knowledge/personal-library/items/{itemId}/editions").path("post");
        assertEquals("personalLibrary.newEdition", library.path("operationId").asText());
        var companion=exportedSpec.path("paths").path("/knowledge/personal-library/editions/{edition}/companion").path("post");
        assertEquals("personalLibrary.companion",companion.path("operationId").asText());
        assertEquals("@ss.hasPermi('knowledge:question:list')",companion.path("x-kb-permission-rule").asText());
        assertEquals("PRD-115-26",companion.path("x-kb-prd-refs").get(0).asText());
        assertEquals("@ss.hasPermi('knowledge:question:list')", library.path("x-kb-permission-rule").asText());
        assertEquals("PRD-115-01", library.path("x-kb-prd-refs").path(0).asText());
        assertTrue(library.path("security").get(0).has("bearerAuth"));
        JsonNode part = exportedSpec.path("paths").path("/knowledge/personal-library/uploads/{id}/parts/{n}").path("put");
        assertEquals("binary", part.at("/requestBody/content/application~1octet-stream/schema/format").asText());
        JsonNode ink = exportedSpec.path("components").path("schemas")
                .path("com.ruoyi.knowledge.personallibrary.LibraryModels.Commit");
        assertTrue(ink.at("/properties/manifest/additionalProperties").asBoolean());
        var delivery = exportedSpec.path("paths").path("/knowledge/product/{id}/delivery").path("get");
        assertEquals("product.delivery", delivery.path("operationId").asText());
        assertEquals("product.attachDeliveryEvidence", exportedSpec.path("paths")
                .path("/knowledge/product/{id}/delivery-evidence").path("post").path("operationId").asText());
        var names = new java.util.HashSet<String>();
        delivery.path("parameters").forEach(p -> names.add(p.path("name").asText()));
        assertEquals(Set.of("id", "versionNo", "assetId", "sha256", "workId", "versionId", "memberId"), names);
        var feedback = exportedSpec.path("paths").path("/knowledge/publications/{id}/xhs-feedback").path("post");
        assertEquals("publication.xhsFeedbackWrite", feedback.path("operationId").asText());
        assertEquals("@ss.hasPermi('knowledge:publication:edit')", feedback.path("x-kb-permission-rule").asText());
        assertTrue(feedback.at("/requestBody/required").asBoolean());
        var lookup = exportedSpec.path("paths").path("/knowledge/publications/{id}/xhs-feedback/{batchKey}").path("get");
        assertEquals("publication.xhsFeedbackRead", lookup.path("operationId").asText());
        assertEquals("@ss.hasPermi('knowledge:publication:query')", lookup.path("x-kb-permission-rule").asText());
        assertUniqueOperationParameters(exportedSpec);
        var deleteBlockers = exportedSpec.path("paths").path("/knowledge/experiences/{id}/delete-blockers").path("get");
        assertEquals("experience.deleteBlockers", deleteBlockers.path("operationId").asText());
        assertEquals("@ss.hasPermi('knowledge:experience:remove')", deleteBlockers.path("x-kb-permission-rule").asText());
        assertEquals("ARCHIVE", deleteBlockers.at(
                "/responses/200/content/application~1json/examples/success/value/data/mode").asText());
        var deleteTemplate = exportedSpec.path("paths").path("/knowledge/experiences/{ids}").path("delete");
        assertEquals("14", deleteTemplate.at(
                "/responses/200/content/application~1json/examples/success/value/data/archivedIds/0").asText());
        var renderJobs = exportedSpec.path("paths").path("/knowledge/render/jobs").path("get");
        assertTrue(java.util.stream.StreamSupport.stream(renderJobs.path("parameters").spliterator(), false)
                .anyMatch(parameter -> "experienceId".equals(parameter.path("name").asText())
                        && "query".equals(parameter.path("in").asText())));
        var removeProduct = exportedSpec.path("paths").path("/knowledge/product/{id}/from-library").path("delete");
        assertEquals("product.removeFromLibrary", removeProduct.path("operationId").asText());
        assertEquals("@ss.hasPermi('knowledge:product:remove')", removeProduct.path("x-kb-permission-rule").asText());
        var intake = exportedSpec.path("paths").path("/knowledge/import/intake").path("post");
        assertEquals("question.intake", intake.path("operationId").asText());
        var environment = exportedSpec.path("paths").path("/knowledge/import/intake/environment").path("get");
        assertEquals("question.intakeEnvironment", environment.path("operationId").asText());
        assertTrue(environment.path("security").isArray());
        assertEquals(0, environment.path("security").size());
        assertEquals("reviseLinks", intake.at("/requestBody/content/application~1json/example/request/records/0/intent").asText());
        var autoReview = exportedSpec.path("paths").path("/knowledge/question/auto-approve-batch").path("post");
        assertEquals("review.autoApproveBatch", autoReview.path("operationId").asText());
        assertTrue(autoReview.at("/requestBody/content/application~1json/example/dryRun").asBoolean());
        assertTrue(java.util.stream.StreamSupport.stream(intake.path("parameters").spliterator(), false)
                .anyMatch(parameter -> "X-KB-Test-Run".equals(parameter.path("name").asText())
                        && "header".equals(parameter.path("in").asText())));
        var templateProducts = exportedSpec.path("paths").path("/knowledge/experiences/{id}/products").path("get");
        var templateProductParameters = new java.util.HashMap<String, JsonNode>();
        templateProducts.path("parameters").forEach(value ->
                templateProductParameters.put(value.path("name").asText(), value));
        assertEquals(Set.of("id", "pageNum", "pageSize", "keyword", "templateVersionId"), templateProductParameters.keySet());
        assertEquals(20, templateProductParameters.get("pageSize").at("/schema/default").asInt());
        assertEquals(100, templateProductParameters.get("pageSize").at("/schema/maximum").asInt());
        assertBooleanQueryParameters(exportedSpec, false);
        assertInternalParameterShapes(exportedSpec);
        assertPublicationContracts(exportedSpec);
        assertProductLibraryContracts(exportedSpec);
        assertClassificationContracts(exportedSpec);
        assertTaskCenterContracts(exportedSpec);
        JsonNode importLookup = exportedSpec.path("paths").path("/knowledge/import/by-key").path("get");
        assertEquals("question.getImportResultByKey", importLookup.path("operationId").asText());
        assertEquals("idempotencyKey", importLookup.path("parameters").get(0).path("name").asText());
        assertEquals("query", importLookup.path("parameters").get(0).path("in").asText());
        assertTrue(importLookup.path("x-kb-business-errors").toString().contains("\"code\":404"));
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("serviceId", "knowledge");
        envelope.put("sourceKind", "registered-mappings");
        envelope.put("sourceDigest", digest);
        envelope.put("specSha256", sha(Files.readAllBytes(specification)));
        envelope.put("coverage", List.of("com.ruoyi.web.controller.knowledge.*", "SysDictDataController"));
        envelope.put("operations", observed);
        Files.writeString(output.resolve("backend-internal-observed.json"),
                json.writerWithDefaultPrettyPrinter().writeValueAsString(envelope) + "\n");
        assertEquals(digest, sourceDigest(root), "Source changed while exporting internal contracts");
        assertFalse(mvc.perform(get("/v3/api-docs/internal")).andReturn().getResponse()
                .getContentAsString().contains("\"paths\""));
    }

    private static void assertUniqueOperationParameters(JsonNode spec) {
        spec.path("paths").properties().forEach(path -> path.getValue().properties().forEach(method -> {
            if (!method.getValue().has("operationId")) { return; }
            Set<String> identities = new java.util.HashSet<>();
            method.getValue().path("parameters").forEach(parameter -> {
                String identity = parameter.path("name").asText() + ":" + parameter.path("in").asText();
                assertTrue(identities.add(identity), method.getValue().path("operationId").asText()
                        + " duplicates parameter " + identity + " at " + method.getKey() + " " + path.getKey());
            });
        }));
    }

    private static void assertTaskCenterContracts(JsonNode spec) {
        String prefix = "/components/schemas/com.ruoyi.knowledge.taskcenter.TaskCenterModels.";
        JsonNode submit = spec.at(prefix + "Submit");
        assertTrue(submit.path("properties").has("spec"));
        assertTrue(submit.at("/properties/spec/$ref").asText().endsWith(".Spec"));
        JsonNode taskSpec = spec.at(prefix + "Spec");
        assertFalse(taskSpec.path("properties").has("raw"), "canonical input cache is not a public field");
        assertTrue(taskSpec.path("properties").has("deliverables"));
        assertTrue(taskSpec.at("/properties/parameters/additionalProperties").asBoolean());
        assertFalse(taskSpec.at("/properties/parameters/properties").has("empty"));
        JsonNode manifest = spec.at(prefix + "Manifest");
        assertFalse(manifest.path("properties").has("raw"));
        assertTrue(manifest.at("/properties/files/items/$ref").asText().endsWith(".ManifestFile"));
        assertEquals(2, spec.at(prefix + "Assignment.Response/properties/payload/anyOf/0/oneOf").size());
        assertTrue(spec.at(prefix + "TaskPage.Response/properties/rows/items/$ref").asText().endsWith(".TaskView.Response"));
        assertTrue(spec.at(prefix + "ResultPage.Response/properties/rows/items/$ref").asText().endsWith(".ResultView.Response"));
        assertTrue(spec.at(prefix + "ResultView.Response/properties/manifest/additionalProperties").asBoolean());
        assertFalse(spec.at(prefix + "ResultView.Response/properties/manifest/properties").has("empty"));
        assertEquals("string", spec.at(prefix + "Confirm/properties/expectedRowVersion/type").asText());
        JsonNode continuation = spec.at(prefix + "Continue");
        assertTrue(continuation.path("required").toString().contains("\"operationKey\""));
        assertTrue(continuation.path("required").toString().contains("\"expectedRowVersion\""));
        assertTrue(continuation.path("properties").has("supplement"));
        assertTrue(continuation.path("properties").has("attachments"));
        for (String field : List.of("parentTaskId", "relationType", "queuedContinuation", "confirmationAvailable")) {
            assertTrue(spec.at(prefix + "TaskView.Response/properties").has(field));
        }
        for (String field : List.of("historyRef", "continuationContext", "inputFiles")) {
            assertTrue(spec.at(prefix + "TaskPayload.Response/properties").has(field));
        }
        assertEquals("taskCenter.continue", spec.at("/paths/~1knowledge~1task-center~1tasks~1{id}~1continue/post/operationId").asText());
        assertEquals("taskCenter.listRounds", spec.at("/paths/~1knowledge~1task-center~1tasks~1{id}~1rounds/get/operationId").asText());
        assertTrue(spec.at(prefix + "RoundPage.Response/properties/rows/items/$ref").asText().endsWith(".RoundView.Response"));
        for (String path : List.of("rounds", "files/{fileId}")) {
            Set<String> names = new java.util.HashSet<>();
            spec.path("paths").path("/knowledge/task-center/tasks/{id}/"+path).path("get").path("parameters")
                    .forEach(parameter -> names.add(parameter.path("name").asText()));
            assertTrue(names.containsAll(List.of("executorId", "executionId")));
        }
        assertEquals("binary",spec.path("paths").path("/knowledge/task-center/executions/{id}/inputs/{assetId}").path("get")
                .path("responses").path("200").path("content").path("application/octet-stream").path("schema").path("format").asText());
    }

    private static void assertPublicationContracts(JsonNode spec) {
        Set<String> anonymous = new java.util.HashSet<>();
        spec.path("paths").properties().forEach(path -> path.getValue().properties().forEach(method -> {
            JsonNode operation = method.getValue();
            if (!"anonymous".equals(operation.path("x-kb-permission-rule").asText())) { return; }
            assertEquals("get", method.getKey());
            assertTrue(operation.has("security"));
            assertEquals(0, operation.path("security").size());
            String operationId = operation.path("operationId").asText();
            anonymous.add(operationId);
            if (operationId.startsWith("publication.")) {
                assertTrue(operation.path("responses").has("404"));
            }
        }));
        assertEquals(Set.of("publication.publicGet", "publication.publicMaterials", "publication.publicRelations",
                "publication.publicAsset", "publication.publicPage", "publication.publicMaterialLinkPage",
                "publication.publicMaterialLinkView", "publication.publicMaterialLinkMaterials",
                "publication.publicMaterialLinkAsset", "question.intakeEnvironment", "courseware.list", "courseware.detail",
                "courseware.file", "courseware.cover", "courseware.legacy"), anonymous);
        JsonNode asset = spec.at("/paths/~1public~1publications~1{shareCode}~1assets~1{assetId}~1content/get/parameters");
        assertTrue(java.util.stream.StreamSupport.stream(asset.spliterator(), false).anyMatch(param ->
                "scope".equals(param.path("name").asText()) && "query".equals(param.path("in").asText())
                && !param.path("required").asBoolean(true)));
        JsonNode page = spec.at("/paths/~1knowledge~1publications/get/parameters");
        Set<String> names = new java.util.HashSet<>();
        page.forEach(parameter -> names.add(parameter.path("name").asText()));
        assertEquals(Set.of("keyword", "status", "outlineId", "kpId", "pageNum", "pageSize"), names);
        JsonNode command = spec.at("/components/schemas/com.ruoyi.knowledge.publication.PublicationModels.Command");
        assertEquals("string", command.at("/properties/expectedRowVersion/type").asText());
        assertFalse(command.path("additionalProperties").asBoolean(true));
        JsonNode materialLink = spec.path("paths").path("/knowledge/publications/{id}/material-link");
        assertEquals("publication.materialLinkIssue", materialLink.path("post").path("operationId").asText());
        assertFalse(materialLink.path("post").path("security").isEmpty());
        assertFalse(materialLink.path("get").path("security").isEmpty());
        String continuityPath = "/knowledge/publications/{id}/catalog-continuity/";
        JsonNode baseline = spec.path("paths").path(continuityPath + "baseline").path("post");
        JsonNode confirm = spec.path("paths").path(continuityPath + "confirm").path("post");
        assertEquals("publication.catalogContinuityBaseline", baseline.path("operationId").asText());
        assertEquals("publication.catalogContinuityConfirm", confirm.path("operationId").asText());
        String permission = "@ss.hasPermi('knowledge:publication:check') && @ss.hasPermi('knowledge:publication:sale')";
        for (JsonNode operation : List.of(baseline, confirm)) {
            assertEquals(permission, operation.path("x-kb-permission-rule").asText());
            assertTrue(operation.path("security").get(0).has("bearerAuth"));
            assertTrue(operation.path("x-kb-business-errors").toString().contains("CATALOG_CONTINUITY_BLOCKED"));
        }
        String requestExample = "/requestBody/content/application~1json/example";
        assertEquals("900041", baseline.at(requestExample + "/chapterIds/900031").asText());
        assertEquals("5", baseline.at(requestExample + "/rowVersion").asText());
        assertEquals("900101", confirm.at(requestExample + "/baselineId").asText());
        assertEquals("binary", spec.path("paths").path("/public/publications/material-links/{id}/{operationId}/{token}/assets/{assetId}")
                .at("/get/responses/200/content/application~1octet-stream/schema/format").asText());
    }

    private static void assertProductLibraryContracts(JsonNode spec) {
        JsonNode list = spec.at("/paths/~1knowledge~1product-library~1list/get");
        Set<String> names = new java.util.HashSet<>();
        list.path("parameters").forEach(parameter -> {
            String name = parameter.path("name").asText();
            names.add(name);
            if ("pageNum".equals(name)) {
                assertEquals(1, parameter.at("/schema/default").asInt());
                assertEquals(1, parameter.at("/schema/minimum").asInt());
            } else if ("pageSize".equals(name)) {
                assertEquals(20, parameter.at("/schema/default").asInt());
                assertEquals(1, parameter.at("/schema/minimum").asInt());
                assertEquals(100, parameter.at("/schema/maximum").asInt());
            }
        });
        assertEquals(Set.of("pageNum", "pageSize", "title", "subject", "subjects", "resourceType", "textbookVersion",
                "grade", "term", "outlineId", "outlineNodeId", "kpId", "containsRole"), names);
        assertEquals("productLibrary.list", list.path("operationId").asText());
        assertFalse(list.path("security").isEmpty());
        JsonNode models = spec.at("/components/schemas");
        JsonNode page = models.path("com.ruoyi.knowledge.productlibrary.ProductLibraryModels.Page.Response");
        assertTrue(page.path("properties").has("rows"));
        assertTrue(page.path("properties").has("pageSize"));
        JsonNode file = models.path("com.ruoyi.knowledge.productlibrary.ProductLibraryModels.ContentFile.Response");
        assertTrue(file.at("/properties/productId/type").toString().contains("string"));
        assertTrue(file.path("properties").has("answerForId"));
        JsonNode command = models.path("com.ruoyi.knowledge.productlibrary.ProductLibraryModels.Register");
        for (String required : List.of("operationKey", "mainProductId", "files")) {
            assertTrue(command.path("required").toString().contains("\"" + required + "\""));
        }
        assertTrue(command.path("properties").has("expectedRowVersion"));
        assertEquals("binary", spec.at("/paths/~1knowledge~1product-library~1{id}~1files~1{memberId}/get/responses/200/content/application~1octet-stream/schema/format").asText());
    }

    private static void assertClassificationContracts(JsonNode spec) {
        JsonNode points = spec.at("/paths/~1knowledge~1product-library~1knowledge-points/get");
        Set<String> fields = new java.util.HashSet<>();
        points.path("parameters").forEach(value -> {
            String name = value.path("name").asText(); fields.add(name);
            if ("parentId".equals(name)) { assertEquals("0", value.at("/schema/default").asText()); }
            if ("pageSize".equals(name)) {
                assertEquals(20, value.at("/schema/default").asInt());
                assertEquals(100, value.at("/schema/maximum").asInt());
            }
        });
        assertEquals(Set.of("parentId", "keyword", "subject", "outlineId", "pageNum", "pageSize"), fields);
        assertEquals("productLibrary.options", spec.at("/paths/~1knowledge~1product-library~1options/get/operationId").asText());
        JsonNode preferences = spec.at("/paths/~1knowledge~1client~1preferences");
        assertEquals("isAuthenticated()", preferences.at("/put/x-kb-permission-rule").asText());
        JsonNode models = spec.at("/components/schemas");
        JsonNode request = models.path("com.ruoyi.knowledge.clientpreference.ClientPreferenceModels.Update");
        assertEquals(Set.of("subject", "textbookVersion", "grade", "term", "rowVersion"),
                new java.util.HashSet<>(request.path("properties").properties().stream().map(java.util.Map.Entry::getKey).toList()));
        assertTrue(request.path("required").toString().contains("rowVersion"));
        assertTrue(allowsNull(request.at("/properties/subject")));
        JsonNode workspace = models.path("com.ruoyi.knowledge.clientpreference.WorkspacePreferenceModels.Preferences");
        assertTrue(allowsNull(workspace.at("/properties/primarySubject")));
        JsonNode repeat = models.path("com.ruoyi.knowledge.layout.KbTemplateOrganization")
                .at("/properties/repeatHeadingPerSection");
        assertTrue(repeat.path("type").toString().contains("boolean"));
        assertTrue(allowsNull(repeat));
        assertFalse(repeat.has("default"));
        assertFalse(models.path("com.ruoyi.knowledge.layout.KbTemplateOrganization")
                .path("required").toString().contains("repeatHeadingPerSection"));
    }

    private void assertBooleanQueryParameters(JsonNode spec, boolean published) throws Exception {
        var mapping = context.getBean("requestMappingHandlerMapping", RequestMappingHandlerMapping.class);
        for (var entry : mapping.getHandlerMethods().entrySet()) {
            var handler = entry.getValue();
            CoreApi marker = handler.getMethodAnnotation(CoreApi.class);
            if (marker == null || marker.published() != published) { continue; }
            Set<String> expected = booleanQueryNames(handler.getMethod(), marker);
            for (String path : entry.getKey().getPatternValues()) {
                for (var method : entry.getKey().getMethodsCondition().getMethods()) {
                    JsonNode operation = spec.path("paths").path(path).path(method.name().toLowerCase(java.util.Locale.ROOT));
                    for (String name : expected) {
                        JsonNode parameter = java.util.stream.StreamSupport.stream(operation.path("parameters").spliterator(), false)
                                .filter(value -> name.equals(value.path("name").asText()) && "query".equals(value.path("in").asText()))
                                .findFirst().orElseThrow(() -> new AssertionError(marker.value() + " missing boolean query " + name));
                        assertTrue(parameter.at("/schema/type").toString().contains("\"boolean\""),
                                marker.value() + " must export boolean query " + name + ": " + parameter.path("schema"));
                        if ("reasonable".equals(name)) {
                            boolean forcedFalse = Set.of("question.list", "reference.materialCandidates").contains(marker.value());
                            assertEquals(!forcedFalse, parameter.at("/schema/default").asBoolean(), marker.value());
                            if (forcedFalse) {
                                assertTrue(parameter.path("description").asText().contains("服务端强制false"));
                                assertTrue(parameter.path("description").asText().contains("客户端传true也不会改变"));
                            }
                        }
                    }
                }
            }
        }
    }

    private static Set<String> booleanQueryNames(java.lang.reflect.Method method, CoreApi marker) throws Exception {
        Set<String> names = new java.util.HashSet<>();
        if (marker.shape() == CoreApi.Shape.PAGE && !marker.value().startsWith("publication.")
                && !"experience.products".equals(marker.value())) { names.add("reasonable"); }
        for (var parameter : method.getParameters()) {
            var query = parameter.getAnnotation(org.springframework.web.bind.annotation.RequestParam.class);
            if (query != null && (parameter.getType() == Boolean.class || parameter.getType() == boolean.class)) {
                names.add(!query.name().isEmpty() ? query.name() : !query.value().isEmpty() ? query.value() : parameter.getName());
            } else if (marker.queryFields().length > 0 && parameter.getType().getName().startsWith("com.ruoyi.")) {
                for (var property : java.beans.Introspector.getBeanInfo(parameter.getType()).getPropertyDescriptors()) {
                    if (List.of(marker.queryFields()).contains(property.getName())
                            && (property.getPropertyType() == Boolean.class || property.getPropertyType() == boolean.class))
                        { names.add(property.getName()); }
                }
            }
        }
        return names;
    }

    private static void assertInternalParameterShapes(JsonNode spec) {
        JsonNode jobs = spec.path("paths").path("/knowledge/render/jobs").path("get");
        JsonNode lookup = java.util.stream.StreamSupport.stream(jobs.path("parameters").spliterator(), false)
                .filter(parameter -> "idempotencyKey".equals(parameter.path("name").asText())).findFirst().orElseThrow();
        assertEquals("query", lookup.path("in").asText());
        assertEquals("string", lookup.at("/schema/type").asText());
        assertFalse(lookup.path("required").asBoolean());
        for (String route : List.of("/knowledge/kp/names", "/knowledge/question/{ids}")) {
            String method = route.endsWith("names") ? "get" : "delete";
            JsonNode parameter = spec.path("paths").path(route).path(method).path("parameters").get(0);
            assertEquals("array", parameter.at("/schema/type").asText());
            assertEquals("string", parameter.at("/schema/items/type").asText());
        }
        JsonNode html = spec.path("paths").path("/knowledge/import/html").path("post");
        assertEquals("array", html.at("/requestBody/content/multipart~1form-data/schema/properties/resources/type").asText());
        JsonNode download = spec.path("paths").path("/knowledge/render/jobs/{id}/outputs/{outputKey}").path("get");
        download.path("parameters").forEach(parameter -> {
            if ("kind".equals(parameter.path("name").asText())) { assertFalse(parameter.path("required").asBoolean()); }
        });
        JsonNode legacy = spec.path("paths").path("/knowledge/question/{ids}").path("delete");
        assertFalse(legacy.at("/responses/200/content/application~1json/examples").has("success"));
    }

    @Test
    void alternativesDoNotExposeSchemasAndConfigListsOnlyCore() throws Exception {
        for (String path : List.of("/v3/api-docs", "/v3/api-docs.yaml", "/v3/api-docs/default",
                "/v3/api-docs/default.yaml", "/v3/api-docs/core.yaml", "/v3/api-docs.yaml/core", "/v3/api-docs/unknown")) {
            String result = mvc.perform(get(path)).andReturn().getResponse().getContentAsString();
            assertFalse(result.contains("\"paths\""), path);
            assertFalse(result.contains("\"schemas\""), path);
        }
        String config = mvc.perform(get("/v3/api-docs/swagger-config")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode value = json.readTree(config);
        assertEquals(1, value.path("urls").size());
        assertEquals("知识库核心接口", value.at("/urls/0/name").asText());
        assertFalse(config.contains("petstore"));
        assertFalse(value.path("persistAuthorization").asBoolean());
        assertTrue(value.path("deepLinking").asBoolean());
        String forwarded = mvc.perform(get("/v3/api-docs/swagger-config").header("X-Forwarded-Prefix", "/dev-api"))
                .andReturn().getResponse().getContentAsString();
        assertTrue(forwarded.contains("/dev-api/v3/api-docs/core"), forwarded);
        mvc.perform(get("/swagger-ui/index.html")).andExpect(status().isOk());
    }

    @Test
    void shelfRequiresLibraryAndProductAndDownloadPermissions() throws Exception {
        String route = "/knowledge/personal-library/shelf?pageNum=1&pageSize=100";
        mvc.perform(get(route)).andExpect(jsonPath("$.code").value(401));
        authenticate(Set.of("knowledge:question:list", "knowledge:product:query", "knowledge:product:list"));
        mvc.perform(get(route).header("Authorization", "Bearer isolated")).andExpect(jsonPath("$.code").value(403));
        authenticate(Set.of("knowledge:question:list", "knowledge:product:query", "knowledge:asset:download"));
        mvc.perform(get(route).header("Authorization", "Bearer isolated")).andExpect(jsonPath("$.code").value(403));
        authenticate(Set.of("knowledge:question:list", "knowledge:product:query",
                "knowledge:product:list", "knowledge:asset:download"));
        var service = context.getBean(com.ruoyi.knowledge.personallibrary.PersonalLibraryService.class);
        when(service.shelf(1, 100)).thenReturn(
                new com.ruoyi.knowledge.personallibrary.LibraryModels.ShelfPage(java.util.List.of(), 0, 1, 100));
        mvc.perform(get(route).header("Authorization", "Bearer isolated"))
                .andExpect(jsonPath("$.code").value(200)).andExpect(jsonPath("$.data.rows").isArray());
    }

    @Test
    void authenticatedInboxSupportsListDeliveryActionAndBinaryDownload() throws Exception {
        String base = "/knowledge/personal-library/inbox";
        String auth = "Bearer isolated";
        mvc.perform(get(base + "?spaceId=s")).andExpect(jsonPath("$.code").value(401));
        authenticate(Set.of("knowledge:source:query"));
        mvc.perform(post(base).contentType("application/json").content("{}").header("Authorization", auth))
                .andExpect(jsonPath("$.code").value(403));
        mvc.perform(get(base + "/entry/files/MAIN?spaceId=s").header("Authorization", auth))
                .andExpect(jsonPath("$.code").value(403));
        authenticate(Set.of("knowledge:question:list"));
        var service = context.getBean(com.ruoyi.knowledge.personallibrary.PersonalLibraryService.class);
        var result = new com.ruoyi.knowledge.personallibrary.LibraryModels.Receipt();
        result.deliveryId = "entry";
        result.status = "PENDING";
        when(service.transact(eq("inbox"), isNull(), argThat(r ->
                r instanceof com.ruoyi.knowledge.personallibrary.InboxModels.Delivery d
                        && "r1".equals(d.resultId) && "b1".equals(d.main.blobId())))).thenReturn(result);
        mvc.perform(post(base).contentType("application/json").content("""
                {"spaceId":"s","resultId":"r1","main":{"blobId":"b1"}}
                """).header("Authorization", auth)).andExpect(jsonPath("$.data.deliveryId").value("entry"));
        when(service.inbox("s",1,50,null,"r1")).thenReturn(
                new com.ruoyi.knowledge.personallibrary.InboxModels.Page("s", List.of(), 0, 1, 50));
        mvc.perform(get(base + "?spaceId=s&resultId=r1").header("Authorization", auth))
                .andExpect(jsonPath("$.data.pageSize").value(50)).andExpect(jsonPath("$.data.spaceId").value("s"));
        when(service.inboxFile("s","entry","MAIN")).thenReturn(
                new com.ruoyi.knowledge.personallibrary.PersonalLibraryService.FileStream(
                        "text/html",3,"hash",stream -> stream.write(new byte[]{1,2,3})));
        mvc.perform(get(base + "/entry/files/MAIN?spaceId=s").header("Authorization", auth))
                .andExpect(header().string("Cache-Control","private, no-store"))
                .andExpect(header().string("X-Content-SHA256","hash"))
                .andExpect(header().string("Content-Disposition","attachment"))
                .andExpect(content().contentType("application/octet-stream")).andExpect(content().bytes(new byte[]{1,2,3}));
        result.status = "SAVED";
        when(service.transact(eq("inbox/actions"), eq("entry"), argThat(r ->
                r instanceof com.ruoyi.knowledge.personallibrary.InboxModels.Action a
                        && "SAVE".equals(a.action) && "9".equals(a.baseRowVersion)))).thenReturn(result);
        mvc.perform(post(base + "/entry/actions").contentType("application/json").content("""
                {"spaceId":"s","action":"SAVE","baseRowVersion":"9"}
                """).header("Authorization", auth)).andExpect(jsonPath("$.data.status").value("SAVED"));
        reset(tokens, service);
    }

    @Test
    void companionIsPrivateAndBindsOnlyTheRouteEdition() throws Exception {
        var route="/knowledge/personal-library/editions/v2/companion";
        var body="""
                {"opId":"o","spaceId":"mine","deviceId":"ipad","itemId":"file","slot":"ANSWER_INLINE",
                 "baseSetId":null,"mainSha256":"main","sha256":"attachment","blobId":"b"}
                """;
        reset(tokens);
        mvc.perform(post(route).contentType("application/json").content(body))
                .andExpect(jsonPath("$.code").value(401));
        authenticate(Set.of("knowledge:source:query"));
        mvc.perform(post(route).header("Authorization","Bearer isolated").contentType("application/json").content(body))
                .andExpect(jsonPath("$.code").value(403));
        authenticate(Set.of("knowledge:question:list"));
        var service=context.getBean(com.ruoyi.knowledge.personallibrary.PersonalLibraryService.class);
        var out=new com.ruoyi.knowledge.personallibrary.LibraryModels.Receipt();
        out.itemId="file";out.editionId="v2";out.answerSetId="new";
        when(service.transact(eq("companion"),eq("v2"),
                argThat(r->r instanceof com.ruoyi.knowledge.personallibrary.LibraryModels.Companion c
                        && "ANSWER_INLINE".equals(c.slot) && "main".equals(c.mainSha256) && "file".equals(c.itemId))))
                .thenReturn(out);
        mvc.perform(post(route).header("Authorization","Bearer isolated").contentType("application/json").content(body))
                .andExpect(jsonPath("$.code").value(200)).andExpect(jsonPath("$.data.editionId").value("v2"))
                .andExpect(jsonPath("$.data.answerSetId").value("new"));
        reset(tokens);
    }

    @Test
    void personalLibraryRequiresLoginAndIndependentShelfPermission() throws Exception {
        var courseware = context.getBean(com.ruoyi.knowledge.courseware.CoursewareService.class);
        var page = new com.ruoyi.knowledge.courseware.Courseware.Page(List.of(),0,List.of());
        when(courseware.list(any(),anyBoolean())).thenReturn(page);
        mvc.perform(get("/public/courseware/list")).andExpect(jsonPath("$.code").value(200));
        mvc.perform(get("/knowledge/courseware/list")).andExpect(jsonPath("$.code").value(401));
        authenticate(Set.of("*:*:*","knowledge:product:edit"));
        mvc.perform(get("/knowledge/courseware/list").header("Authorization","Bearer isolated"))
                .andExpect(jsonPath("$.code").value(403));
        authenticate(1L,"admin-test",Set.of("*:*:*"));
        mvc.perform(get("/knowledge/courseware/list").header("Authorization","Bearer isolated"))
                .andExpect(jsonPath("$.code").value(200));
        reset(tokens);
        String route="/knowledge/personal-library";
        mvc.perform(get(route+"/manifest?spaceId=space-1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(401));
        authenticate(Set.of("knowledge:source:query"));
        mvc.perform(get(route+"/usage").header("Authorization","Bearer isolated"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(403));
        authenticate(Set.of("knowledge:question:list"));
        mvc.perform(post(route+"/items/from-product").header("Authorization","Bearer isolated")
                        .contentType("application/json").content("{}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(403));
        var service=context.getBean(com.ruoyi.knowledge.personallibrary.PersonalLibraryService.class);
        when(service.usage()).thenReturn(new com.ruoyi.knowledge.personallibrary.LibraryModels.Usage("0",null,"0"));
        mvc.perform(get(route+"/usage").header("Authorization","Bearer isolated"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.usedBytes").value("0"));
    }

    @Test
    void authorizationAndLongSerializationRemainRuntimeBehavior() throws Exception {
        mvc.perform(get("/knowledge/question/1")).andExpect(status().isOk()).andExpect(jsonPath("$.code").value(401));
        authenticate(Set.of("knowledge:source:query"));
        mvc.perform(get("/knowledge/question/1").header("Authorization", "Bearer isolated"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(403));
        authenticate(Set.of("knowledge:question:query"));
        KbQuestion question = new KbQuestion();
        question.setId(Long.MAX_VALUE);
        question.setRowVersion(Long.MAX_VALUE);
        question.setChapterNames(List.of(new KbQuestion.ChapterName("3", "Chapter", "8")));
        when(questions.get(1L)).thenReturn(question);
        mvc.perform(get("/knowledge/question/1").header("Authorization", "Bearer isolated"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.id").value(Long.toString(Long.MAX_VALUE)))
                .andExpect(jsonPath("$.data.rowVersion").value(Long.toString(Long.MAX_VALUE)))
                .andExpect(jsonPath("$.data.relationshipReview.needsReview").value(true))
                .andExpect(jsonPath("$.data.chapterNames[0].outlineId").value("8"));
        verify(questions).get(1L);
    }

    @org.junit.jupiter.api.AfterEach
    void clearPageContext() {
        com.ruoyi.common.utils.PageUtils.clearPage();
    }

    @Test
    void schemaTypesPreserveIdsAndOptionalDataWithoutInternalModels() throws Exception {
        JsonNode spec = json.readTree(mvc.perform(get("/v3/api-docs/core")).andReturn().getResponse().getContentAsString());
        JsonNode models = spec.at("/components/schemas");
        assertTrue(models.path("com.ruoyi.knowledge.domain.KbQuestion.Response").at("/properties/id/type").toString().contains("string"));
        assertEquals("string", models.path("com.ruoyi.knowledge.importing.dto.KbRecordsRequest.Record")
                .at("/properties/rowVersion/type").asText());
        assertTrue(models.path("com.ruoyi.knowledge.storage.domain.KbAsset.Response")
                .at("/properties/fileSize/type").toString().contains("string"));
        assertTrue(models.path("com.ruoyi.knowledge.domain.KbProduct")
                .at("/properties/primaryProductId/writeOnly").asBoolean());
        JsonNode responseParent = models.path("com.ruoyi.knowledge.domain.KbProduct.Response")
                .at("/properties/primaryProductId");
        assertTrue(responseParent.isMissingNode() || responseParent.path("writeOnly").asBoolean());
        assertFalse(models.path("com.ruoyi.knowledge.importing.dto.KbRecordsRequest").path("additionalProperties").asBoolean(true));
        assertFalse(models.has("com.ruoyi.common.core.domain.entity.SysUser"));
        assertTrue(models.path("com.ruoyi.knowledge.domain.dto.KbOutlineOptions.Option.Response").path("properties").has("label"));
        assertTrue(models.path("com.ruoyi.knowledge.importing.dto.KbRecordsRequest.Option").path("properties").has("html"));
        JsonNode byKey = spec.path("paths").path("/knowledge/asset/by-key").path("get");
        JsonNode required = byKey.at("/responses/200/content/application~1json/schema/oneOf/0/required");
        assertFalse(required.toString().contains("data"));
        JsonNode detail = spec.path("paths").path("/knowledge/question/{id}").path("get");
        assertTrue(detail.at("/responses/200/content/application~1json/schema/oneOf/0/required").toString().contains("data"));
        JsonNode list = spec.path("paths").path("/knowledge/question/list").path("get");
        for (JsonNode parameter : list.path("parameters")) {
            if (parameter.path("name").asText().equals("pageSize")) {
                assertEquals("integer", parameter.at("/schema/type").asText());
                assertFalse(parameter.path("schema").has("maximum"));
            } else if (parameter.path("name").asText().equals("reasonable")) {
                assertFalse(parameter.at("/schema/default").asBoolean());
                assertTrue(parameter.path("description").asText().contains("末页"));
            }
        }
    }

    @Test
    void optionalAggregateNullsDeserializeAndRequiredInputsStayNonNull() throws Exception {
        authenticate(Set.of("knowledge:source:add", "knowledge:source:query", "knowledge:product:add", "knowledge:product:query"));
        JsonNode models = json.readTree(mvc.perform(get("/v3/api-docs/core")).andReturn().getResponse().getContentAsString())
                .at("/components/schemas");
        var contracts = new CoreApiContracts();
        for (String kind : List.of("source", "product")) {
            String id = kind.equals("source") ? "source.register" : "product.archive";
            var body = (com.fasterxml.jackson.databind.node.ObjectNode) json.valueToTree(contracts.require(id).requestExample());
            List<String> fields = kind.equals("source")
                    ? List.of("profile", "outlineScopes", "declaredKpIds", "regions", "examDetail")
                    : List.of("profile", "outlineScopes", "declaredKpIds", "regions", "questionRefs", "referenceSources",
                            "expectedMaterialRowVersion", "sourceTemplateArchive");
            String modelName = "com.ruoyi.knowledge.dto.KbAgent" + (kind.equals("source") ? "Source" : "Product") + "Request";
            JsonNode model = models.path(modelName);
            for (String field : fields) {
                body.putNull(field);
                assertTrue(allowsNull(model.path("properties").path(field)), field);
            }
            assertFalse(allowsNull(model.at("/properties/externalKey")));
            assertFalse(allowsNull(model.path("properties").path(kind)));
            assertTrue(model.path("required").toString().contains(kind));
            mvc.perform(post("/knowledge/agent/" + kind).header("Authorization", "Bearer isolated")
                            .contentType("application/json").content(body.toString()))
                    .andExpect(jsonPath("$.code").value(200));
        }
        var source = org.mockito.ArgumentCaptor.forClass(com.ruoyi.knowledge.dto.KbAgentSourceRequest.class);
        var product = org.mockito.ArgumentCaptor.forClass(com.ruoyi.knowledge.dto.KbAgentProductRequest.class);
        verify(ingestion).saveSource(source.capture(), anyString());
        verify(ingestion).saveProduct(product.capture(), anyString());
        assertNotNull(source.getValue().source());
        assertNull(source.getValue().profile());
        assertNull(source.getValue().examDetail());
        assertNotNull(product.getValue().product());
        assertNull(product.getValue().questionRefs());
        assertNull(product.getValue().expectedMaterialRowVersion());
        assertNull(product.getValue().sourceTemplateArchive());
    }

    @Test
    void sourceTemplateArchiveHasTypedFieldsAndRejectsUnknownVersionMembers() throws Exception {
        authenticate(Set.of("knowledge:product:add", "knowledge:product:query"));
        JsonNode models = json.readTree(mvc.perform(get("/v3/api-docs/core")).andReturn().getResponse().getContentAsString())
                .at("/components/schemas");
        String archiveName = "com.ruoyi.knowledge.layout.KbSourceTemplateArchive";
        JsonNode templateArchive = models.path(archiveName);
        assertFalse(templateArchive.path("additionalProperties").asBoolean(true));
        assertTrue(templateArchive.path("required").toString().contains("fileSha256"));
        JsonNode templateReference = models.path(archiveName + ".TemplateRef");
        assertFalse(templateReference.path("additionalProperties").asBoolean(true));
        assertTrue(templateReference.path("required").toString().contains("templateVersionId"));
        var body = (com.fasterxml.jackson.databind.node.ObjectNode) json.valueToTree(
                new CoreApiContracts().require("product.archive").requestExample());
        var archive = body.putObject("sourceTemplateArchive")
                .put("role", "STUDENT").put("sourceAssetId", "70521")
                .put("sourceSha256", "a".repeat(64)).put("fileSha256", "b".repeat(64));
        var reference = archive.putObject("templateRef").put("templateId", "39").put("templateVersionId", "66")
                .put("versionNo", 1).put("definitionHash", "c".repeat(64));
        mvc.perform(post("/knowledge/agent/product").header("Authorization", "Bearer isolated")
                        .contentType("application/json").content(body.toString()))
                .andExpect(jsonPath("$.code").value(200));
        var product = org.mockito.ArgumentCaptor.forClass(com.ruoyi.knowledge.dto.KbAgentProductRequest.class);
        verify(ingestion).saveProduct(product.capture(), anyString());
        assertEquals("66", product.getValue().sourceTemplateArchive().templateRef().templateVersionId());
        assertEquals("b".repeat(64), product.getValue().sourceTemplateArchive().fileSha256());

        reference.put("claimedRenderJobId", "1");
        mvc.perform(post("/knowledge/agent/product").header("Authorization", "Bearer isolated")
                        .contentType("application/json").content(body.toString()))
                .andExpect(jsonPath("$.code").value(400));
        verifyNoMoreInteractions(ingestion);
    }

    @Test
    void nestedUnknownImportMembersAreRejectedByJacksonAndDocumented() throws Exception {
        authenticate(Set.of("knowledge:import:execute"));
        JsonNode models = json.readTree(mvc.perform(get("/v3/api-docs/core")).andReturn().getResponse().getContentAsString())
                .at("/components/schemas");
        var valid = (com.fasterxml.jackson.databind.node.ObjectNode) json.valueToTree(
                new CoreApiContracts().require("question.importRecords").requestExample());
        for (String type : List.of("Record", "Item", "Option", "Resource", "HtmlMetadata")) {
            String modelName = type.equals("HtmlMetadata") ? "com.ruoyi.knowledge.html.HtmlMetadata"
                    : "com.ruoyi.knowledge.importing.dto.KbRecordsRequest." + type;
            assertFalse(models.path(modelName).path("additionalProperties").asBoolean(true), type);
            var body = valid.deepCopy();
            var record = (com.fasterxml.jackson.databind.node.ObjectNode) body.path("records").get(0);
            com.fasterxml.jackson.databind.node.ObjectNode target = switch (type) {
                case "Record" -> record;
                case "Item" -> record.putArray("items").addObject().put("key", "a").put("stem", "示例题干");
                case "Option" -> record.putArray("options").addObject().put("key", "A").put("text", "示例选项");
                case "Resource" -> body.putArray("resources").addObject().put("key", "example.png").put("assetId", "1");
                default -> record.withObject("metadata");
            };
            target.put("notAField", 1);
            mvc.perform(post("/knowledge/import/records").header("Authorization", "Bearer isolated")
                            .contentType("application/json").content(body.toString()))
                    .andExpect(jsonPath("$.code").value(400));
        }
        verifyNoInteractions(imports);
    }

    private static boolean allowsNull(JsonNode schema) {
        if (schema.path("type").toString().contains("null")) {
            return true;
        }
        for (JsonNode branch : schema.path("anyOf")) {
            if (allowsNull(branch)) {
                return true;
            }
        }
        return false;
    }

    @Test
    void periodReportRequiresDedicatedReaderAndRejectsUnexpectedParameters() throws Exception {
        String route = "/knowledge/reports/period";
        var permissions = Set.of("knowledge:question:list", "knowledge:kp:list", "knowledge:product:list");
        authenticate(permissions);
        var request = get(route).param("kind", "day").param("end", "2026-12-25")
                .header("Authorization", "Bearer isolated");
        var denied = mvc.perform(request).andReturn().getResponse();
        assertEquals(403, json.readTree(denied.getContentAsString()).path("code").asInt());
        var reader = new SysUser();
        reader.setUserId(900002L);
        var role = new com.ruoyi.common.core.domain.entity.SysRole();
        role.setRoleKey("kb_cli_codex_materials");
        reader.setRoles(List.of(role));
        when(tokens.getLoginUser(any())).thenReturn(new LoginUser(900002L, 1L, reader, permissions));
        var service = context.getBean(com.ruoyi.knowledge.report.ReportPeriodService.class);
        var date = java.time.LocalDate.parse("2026-12-25");
        var snapshot = new com.ruoyi.knowledge.report.ReportPeriod.Snapshot("kb-report-period/v1",
                "day", "2026-12-26T05:00:00", "+08:00", date.minusDays(1), date, date.plusDays(1),
                null, null, null, List.of(), null, null, null, null, null, null, null);
        when(service.read("day", "2026-12-25")).thenReturn(snapshot);
        var data = json.readTree(mvc.perform(request).andReturn().getResponse().getContentAsString()).path("data");
        assertEquals("2026-12-25", data.path("start").asText());
        assertEquals("2026-12-26", data.path("endExclusive").asText());
        var rejected = mvc.perform(get(route).param("kind", "day", "week").param("end", "2026-12-25")
                .header("Authorization", "Bearer isolated")).andReturn().getResponse();
        assertEquals(400, json.readTree(rejected.getContentAsString()).path("code").asInt());
    }

    @Test
    void tokenCannotExposeAlternateDocuments() throws Exception {
        authenticate(Set.of("*:*:*"));
        for (String path : List.of("/v3/api-docs", "/v3/api-docs/default", "/v3/api-docs.yaml/core", "/v3/api-docs/core.yaml")) {
            var response = mvc.perform(get(path).header("Authorization", "Bearer isolated")).andReturn().getResponse();
            assertEquals(403, response.getStatus(), path);
            assertFalse(response.getContentAsString().contains("\"paths\""));
        }
    }

    @Test
    void internalContractCanBeCompleteWithoutPublication() throws Exception {
        var method = InternalContractFixture.class.getDeclaredMethod("lookup");
        CoreApi marker = method.getAnnotation(CoreApi.class);
        assertFalse(marker.published());
        assertTrue(new CoreApiContracts().complete(marker.value()));
        assertFalse(new CoreApiContracts().complete("missing.contract"));
        assertFalse(com.ruoyi.web.core.config.SwaggerConfig.isPublished(method));
        var operation = new io.swagger.v3.oas.models.Operation().operationId("untouched-internal");
        new CoreApiDocumentation(new CoreApiContracts()).customize(operation,
                new org.springframework.web.method.HandlerMethod(new InternalContractFixture(), method));
        assertEquals("untouched-internal", operation.getOperationId());
    }

    @Test
    void responseNullabilityMatchesJacksonWithoutRelaxingInputSchema() throws Exception {
        authenticate(Set.of("knowledge:source:query"));
        var region = new com.ruoyi.knowledge.catalog.KbRegion();
        region.setRegionCode("00000000");
        when(regions.region("00000000")).thenReturn(region);
        JsonNode body = json.readTree(mvc.perform(get("/knowledge/region/00000000")
                .header("Authorization", "Bearer isolated")).andReturn().getResponse().getContentAsString());
        assertTrue(body.path("data").has("parentCode"));
        assertTrue(body.at("/data/parentCode").isNull());
        JsonNode spec = json.readTree(mvc.perform(get("/v3/api-docs/core")).andReturn().getResponse().getContentAsString());
        JsonNode types = spec.path("components").path("schemas").path("com.ruoyi.knowledge.catalog.KbRegion.Response")
                .at("/properties/parentCode/type");
        assertTrue(types.toString().contains("null"));
        assertTrue(types.toString().contains("string"));
        JsonNode input = spec.path("components").path("schemas")
                .path("com.ruoyi.knowledge.importing.dto.KbRecordsRequest").at("/properties/schemaVersion/type");
        assertEquals("string", input.asText());
    }

    @org.springframework.web.bind.annotation.RestController
    static class InternalContractFixture {
        @CoreApi(value = "question.get", response = KbQuestion.class, published = false)
        @org.springframework.web.bind.annotation.GetMapping("/internal-contract-fixture")
        public void lookup() { }
    }

    @Test
    void emptyByKeyAndMultipartKeepExistingAuthorizationAndShape() throws Exception {
        authenticate(Set.of("knowledge:source:query"));
        mvc.perform(get("/knowledge/agent/source/by-key").param("externalKey", "missing")
                        .header("Authorization", "Bearer isolated"))
                .andExpect(jsonPath("$.code").value(200)).andExpect(jsonPath("$.data").doesNotExist());
        var file = new org.springframework.mock.web.MockMultipartFile("file", "example.txt", "text/plain", new byte[]{1, 2, 3});
        mvc.perform(multipart("/knowledge/asset/upload").file(file).param("purpose", "SOURCE_ORIGINAL")
                        .header("Authorization", "Bearer isolated"))
                .andExpect(jsonPath("$.code").value(403));
        verifyNoInteractions(assets);
        authenticate(Set.of("knowledge:asset:upload"));
        var asset = new com.ruoyi.knowledge.storage.domain.KbAsset();
        asset.setAssetId(Long.MAX_VALUE);
        asset.setFileSize(3L);
        asset.setStatus("READY");
        when(assets.upload(any(), eq("SOURCE_ORIGINAL"), isNull(), eq("fixture"))).thenReturn(asset);
        mvc.perform(multipart("/knowledge/asset/upload").file(file).param("purpose", "SOURCE_ORIGINAL")
                        .param("idempotencyKey", "fixture").header("Authorization", "Bearer isolated"))
                .andExpect(jsonPath("$.data.assetId").value(Long.toString(Long.MAX_VALUE)))
                .andExpect(jsonPath("$.data.fileSize").value("3"));
    }

    @Test
    void incompatibleSvgQuestionImageReportsBadInputBeforeAssetRegistration() throws Exception {
        var mapper = mock(com.ruoyi.knowledge.storage.mapper.KbAssetMapper.class);
        var storage = mock(com.ruoyi.knowledge.storage.ObjectStorage.class);
        var properties = new com.ruoyi.knowledge.storage.KbStorageProperties();
        properties.setBucket("fixture-bucket");
        var tx = mock(org.springframework.transaction.PlatformTransactionManager.class);
        var actual = new com.ruoyi.knowledge.storage.KbAssetServiceImpl(mapper, storage, properties, tx);
        authenticate(Set.of("knowledge:asset:upload"));
        when(assets.upload(any(), eq("QUESTION_IMAGE"), isNull(), eq("svg-fixture"))).thenAnswer(call ->
                actual.upload(call.getArgument(0), call.getArgument(1), call.getArgument(2), call.getArgument(3)));
        String svg = "<svg width='1' height='1' aria-labelledby='title'><title id='title'>旋转图</title>"
                + "<rect width='1' height='1'/></svg>";
        var file = new org.springframework.mock.web.MockMultipartFile("file", "figure.svg", "image/svg+xml",
                svg.getBytes(java.nio.charset.StandardCharsets.UTF_8));

        mvc.perform(multipart("/knowledge/asset/upload").file(file).param("purpose", "QUESTION_IMAGE")
                        .param("idempotencyKey", "svg-fixture").header("Authorization", "Bearer isolated"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.msg").value("题图上传失败：SVG 未通过静态图形校验。请核对原图后导出为同图 PNG 再上传。"));
        verifyNoInteractions(mapper, storage);
    }

    @Test
    void boundExecutionInputStreamsOriginalBytesWithoutGlobalAssetPermission() throws Exception {
        authenticate(Set.of("knowledge:client:query"));
        mvc.perform(get("/knowledge/task-center/executions/current/inputs/1").param("executorId","mac").header("Authorization","Bearer isolated"))
                .andExpect(jsonPath("$.code").value(403)); verifyNoInteractions(taskInputs,assets);
        authenticate(Set.of("knowledge:client:execute")); byte[] bytes="原始参考文件字节".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        when(taskInputs.file("current","1","mac")).thenReturn(new com.ruoyi.knowledge.taskcenter.TaskCenterModels.InputFile("1",1,"参考.pdf","application/pdf",bytes.length,"0".repeat(64),null));
        when(assets.openTaskContent(1L)).thenAnswer(invocation->new java.io.ByteArrayInputStream(bytes));
        mvc.perform(get("/knowledge/task-center/executions/current/inputs/1").param("executorId","mac").header("Authorization","Bearer isolated"))
                .andExpect(content().contentType("application/octet-stream")).andExpect(content().bytes(bytes))
                .andExpect(header().string("X-Content-Type-Options","nosniff")).andExpect(header().string("Cache-Control","private, no-store"));
        when(taskInputs.file("current","2","mac")).thenThrow(new com.ruoyi.common.exception.ServiceException("文件不属于当前执行的冻结参考",403));
        mvc.perform(get("/knowledge/task-center/executions/current/inputs/2").param("executorId","mac").header("Authorization","Bearer isolated"))
                .andExpect(jsonPath("$.code").value(403));
        mvc.perform(get("/knowledge/asset/1/content").header("Authorization","Bearer isolated")).andExpect(jsonPath("$.code").value(403));
        verify(assets,times(1)).openTaskContent(1L);
        verify(assets,never()).openTaskContent(2L);
        verify(assets,never()).openContent(any());
    }

    @Test
    void binarySuccessJsonFailureAndPartialImportAreDifferentResults() throws Exception {
        authenticate(Set.of("knowledge:question:export", "knowledge:import:execute"));
        when(exports.export(any())).thenReturn(new byte[]{80, 75, 3, 4});
        mvc.perform(post("/knowledge/export/questions").header("Authorization", "Bearer isolated")
                        .contentType("application/json").content("{\"questionIds\":[\"1\"]}"))
                .andExpect(content().contentType("application/zip")).andExpect(content().bytes(new byte[]{80, 75, 3, 4}));
        when(exports.export(any())).thenThrow(new com.ruoyi.common.exception.ServiceException("示例导出拒绝"));
        mvc.perform(post("/knowledge/export/questions").header("Authorization", "Bearer isolated")
                        .contentType("application/json").content("{\"questionIds\":[\"1\"]}"))
                .andExpect(content().contentTypeCompatibleWith("application/json")).andExpect(jsonPath("$.code").value(500));
        var batch = new com.ruoyi.knowledge.importing.domain.KbImportBatch();
        batch.setBatchId(Long.MAX_VALUE);
        batch.setStatus("PARTIAL");
        batch.setSuccessCount(1);
        batch.setFailureCount(1);
        var failed = new com.ruoyi.knowledge.importing.domain.KbImportItem();
        failed.setClientKey("fixture-failed");
        failed.setStatus("FAILED");
        failed.setMessage("示例逐项拒绝");
        batch.setItems(List.of(failed));
        when(imports.importRecords(any(), isNull())).thenReturn(batch);
        mvc.perform(post("/knowledge/import/records").header("Authorization", "Bearer isolated")
                        .contentType("application/json").content("{\"schemaVersion\":\"kb-question-records/v1\",\"records\":[]}"))
                .andExpect(jsonPath("$.code").value(200)).andExpect(jsonPath("$.data.status").value("PARTIAL"))
                .andExpect(jsonPath("$.data.items[0].status").value("FAILED"));
        mvc.perform(post("/knowledge/import/records").header("Authorization", "Bearer isolated")
                        .contentType("application/json").content("{\"notAField\":1}"))
                .andExpect(jsonPath("$.code").value(400));
    }

    private static Set<String> expectedCorePaths() {
        return Set.of(
                "POST /knowledge/asset/upload", "GET /knowledge/asset/by-key", "GET /knowledge/asset/{assetId}",
                "GET /knowledge/asset/{assetId}/content", "POST /knowledge/agent/source", "GET /knowledge/source/list",
                "GET /knowledge/source/{id}", "GET /knowledge/agent/source/by-key", "GET /knowledge/import/schema",
                "POST /knowledge/import/records", "GET /knowledge/import/{batchId}", "POST /knowledge/import/{batchId}/resume",
                "GET /knowledge/question/list", "GET /knowledge/question/{id}", "POST /knowledge/export/questions",
                "POST /knowledge/agent/product", "GET /knowledge/product/list", "GET /knowledge/product/{id}",
                "GET /knowledge/agent/product/by-key", "GET /system/dict/data/type/{dictType}",
                "GET /knowledge/outline/options", "GET /knowledge/outline/list", "GET /knowledge/outline/{id}",
                "GET /knowledge/kp/list", "GET /knowledge/kp/{id}", "GET /knowledge/region/list", "GET /knowledge/region/{code}",
                "GET /knowledge/material/list", "GET /knowledge/material/{id}");
    }

    @Test
    void teachingArchiveAcceptsOnlyExecutionPermissionWithoutProductWritePermissions() throws Exception {
        String route = "/knowledge/task-center/executions/current/teaching-archive";
        String sha = "a".repeat(64);
        String request = json.writeValueAsString(Map.of(
                "lease", Map.of("executorId", "mac", "epoch", "1", "leaseToken", "example-only"),
                "inputHash", sha, "resolvedInputHash", sha,
                "files", List.of(Map.of("fileId", "student", "assetId", "10", "role", "STUDENT",
                        "sha256", sha, "size", 500, "pageCount", 2))));
        authenticate(Set.of("knowledge:client:query", "knowledge:client:submit"));
        mvc.perform(post(route).header("Authorization", "Bearer isolated").contentType("application/json").content(request))
                .andExpect(jsonPath("$.code").value(403));
        verifyNoInteractions(teachingArchive);

        authenticate(Set.of("knowledge:client:execute"));
        var exact = new com.ruoyi.knowledge.productlibrary.ProductLibraryModels.VersionView(
                "version-exact", "work-exact", 1, "READY", List.of(), 1000L, null);
        when(teachingArchive.archive(eq("current"), any())).thenReturn(exact);
        mvc.perform(post(route).header("Authorization", "Bearer isolated").contentType("application/json").content(request))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.id").value("version-exact"));
    }

    @Test
    void batchReceiptRoutesHideForeignAndMissingBatchesFromEveryAuthorizedRole() throws Exception {
        var mapper = mock(KbImportMapper.class);
        var evidence = mock(IKbAssetService.class);
        var lookup = new KbImportServiceImpl(mapper, null, null, null, null, null, null);
        var intake = new QuestionIntakeService(null, null, null, lookup, evidence, null, null, null, null, null);
        var importBean = context.getBean(IKbImportService.class);
        var intakeBean = context.getBean(QuestionIntakeService.class);
        var storageBean = context.getBean(ObjectStorage.class);

        var row = new KbImportBatch();
        row.setBatchId(4L);
        row.setCreateBy("receipt-owner");
        row.setIdempotencyKey("isolated-a04");
        when(mapper.selectBatch(4L)).thenReturn(row);
        when(mapper.selectByKey("receipt-owner", "isolated-a04")).thenReturn(row);
        byte[] saved = """
                {"schemaVersion":"question-intake/v2","intake":[{"clientKey":"receipt-item"}]}
                """.getBytes(StandardCharsets.UTF_8);
        var asset = new KbAsset();
        asset.setAssetId(5L);
        asset.setPurpose(QuestionIntakeService.ASSET_PURPOSE);
        asset.setFileSize((long) saved.length);
        asset.setSha256(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(saved)));
        when(evidence.findOwnUpload(anyString())).thenReturn(asset);
        when(evidence.openContent(5L)).thenAnswer(call -> new ByteArrayInputStream(saved));
        when(importBean.get(anyLong())).thenAnswer(call -> lookup.get(call.getArgument(0)));
        when(importBean.getByKey(anyString())).thenAnswer(call -> lookup.getByKey(call.getArgument(0)));
        when(intakeBean.get(anyLong())).thenAnswer(call -> intake.get(call.getArgument(0)));
        when(storageBean.provider()).thenReturn("ALIYUN_OSS");

        var routes = List.of("/knowledge/import/4", "/knowledge/import/intake/4",
                "/knowledge/import/by-key?idempotencyKey=isolated-a04");
        var queryPermission = Set.of("knowledge:import:query");
        try {
            for (String route : routes) {
                mvc.perform(get(route)).andExpect(status().isOk()).andExpect(jsonPath("$.code").value(401))
                        .andExpect(jsonPath("$.data").doesNotExist());
            }
            authenticate(7L, "receipt-stranger", Set.of());
            assertReceiptDenied(routes, 403);
            authenticate(7L, "receipt-stranger", queryPermission);
            assertReceiptDenied(routes, 404);
            authenticate(1L, "receipt-admin", Set.of("*:*:*"));
            assertReceiptDenied(routes, 404);
            verifyNoInteractions(evidence);
            verify(mapper, never()).selectItems(anyLong());
            verify(mapper, never()).selectResources(anyLong());

            authenticate(6L, "receipt-owner", queryPermission);
            mvc.perform(get(routes.get(0)).header("Authorization", "Bearer isolated"))
                    .andExpect(jsonPath("$.code").value(200)).andExpect(jsonPath("$.data.batchId").value("4"));
            mvc.perform(get(routes.get(1)).header("Authorization", "Bearer isolated"))
                    .andExpect(jsonPath("$.code").value(200)).andExpect(jsonPath("$.data.batch.batchId").value("4"))
                    .andExpect(jsonPath("$.data.intake[0].clientKey").value("receipt-item"));
            mvc.perform(get(routes.get(2)).header("Authorization", "Bearer isolated"))
                    .andExpect(jsonPath("$.code").value(200)).andExpect(jsonPath("$.data.batchId").value("4"));
            assertReceiptDenied(List.of("/knowledge/import/5", "/knowledge/import/intake/5"), 404);
        } finally {
            reset(importBean, intakeBean, storageBean);
        }
    }

    private void assertReceiptDenied(List<String> routes, int code) throws Exception {
        for (String route : routes) {
            mvc.perform(get(route).header("Authorization", "Bearer isolated"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(code))
                    .andExpect(jsonPath("$.data").doesNotExist());
        }
    }

    private void authenticate(Set<String> permissions) {
        authenticate(900001L, "isolated-api-test", permissions);
    }

    private void authenticate(long userId, String username, Set<String> permissions) {
        SysUser user = new SysUser();
        user.setUserId(userId);
        user.setUserName(username);
        LoginUser login = new LoginUser(userId, 1L, user, permissions);
        when(tokens.getLoginUser(any())).thenAnswer(invocation -> {
            jakarta.servlet.http.HttpServletRequest request = invocation.getArgument(0);
            return request != null && "Bearer isolated".equals(request.getHeader("Authorization")) ? login : null;
        });
    }

    private List<Map<String, Object>> observed() throws Exception {
        var mapping = context.getBean("requestMappingHandlerMapping", RequestMappingHandlerMapping.class);
        List<Map<String, Object>> result = new ArrayList<>();
        Path backend = backendRoot(projectRoot());
        for (var entry : mapping.getHandlerMethods().entrySet()) {
            var handler = entry.getValue();
            if (!handler.getBeanType().getName().startsWith("com.ruoyi.web.controller.")) {
                continue;
            }
            CoreApi marker = handler.getMethodAnnotation(CoreApi.class);
            String sourceFile = "backend/ruoyi-admin/src/main/java/" + handler.getBeanType().getName().replace('.', '/') + ".java";
            for (var method : entry.getKey().getMethodsCondition().getMethods()) {
                for (String path : entry.getKey().getPatternValues()) {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("method", method.name());
                    item.put("path", path);
                    item.put("core", marker != null && marker.published());
                    item.put("contractComplete", marker != null && new CoreApiContracts().complete(marker.value()));
                    if (marker != null) {
                        item.put("operationId", marker.value());
                        item.put("anonymous", marker.anonymous());
                    }
                    item.put("source", handler.getBeanType().getName() + "#" + handler.getMethod().getName());
                    item.put("sourceFile", sourceFile);
                    item.put("sourceHash", sha(Files.readAllBytes(backend.resolve(sourceFile.substring("backend/".length())))));
                    result.add(item);
                }
            }
        }
        result.sort(Comparator.comparing(item -> item.get("path") + " " + item.get("method")));
        return result;
    }

    static Path projectRoot() {
        Path standalone = null;
        for (Path path = Path.of("").toAbsolutePath(); path != null; path = path.getParent()) {
            Path integratedBackend = path.resolve("backend");
            if (Files.isDirectory(integratedBackend.resolve("ruoyi-admin"))
                    && (standalone == null || standalone.equals(integratedBackend))) {
                return path;
            }
            if (standalone == null && Files.isRegularFile(path.resolve("ruoyi-admin/pom.xml"))) {
                standalone = path;
            }
        }
        if (standalone == null) throw new IllegalStateException("Cannot find the backend source tree");
        return standalone;
    }

    private static Path backendRoot(Path root) {
        return Files.isDirectory(root.resolve("backend/ruoyi-admin")) ? root.resolve("backend") : root;
    }

    static String sourceDigest(Path root) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        Path backend = backendRoot(root);
        try (var stream = Files.walk(backend)) {
            List<Path> paths = stream.filter(Files::isRegularFile)
                    .filter(path -> !path.toString().matches(".*[/](target|\\.git|\\.runtime|node_modules)[/].*"))
                    .filter(path -> path.toString().matches(".*\\.(java|xml|yml|yaml|json|properties)$"))
                    .sorted(Comparator.comparing(path -> backend.relativize(path).toString())).toList();
            for (Path path : paths) {
                String row = "backend/" + backend.relativize(path) + "\0" + sha(Files.readAllBytes(path)) + "\n";
                digest.update(row.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static String sha(byte[] input) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input));
    }
}
