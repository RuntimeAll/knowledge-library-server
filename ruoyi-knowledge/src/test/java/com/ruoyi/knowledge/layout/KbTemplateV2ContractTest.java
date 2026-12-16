package com.ruoyi.knowledge.layout;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.SecurityUtils;
import com.ruoyi.knowledge.mapper.KbExperienceProductBindingMapper;
import com.ruoyi.knowledge.mapper.KbLayoutMapper;
import com.ruoyi.knowledge.service.impl.KnowledgeDictionary;
import com.ruoyi.knowledge.storage.IKbAssetService;
import java.util.List;
import org.junit.jupiter.api.Test;

class KbTemplateV2ContractTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String EXAM = """
      {"schemaVersion":"kb-template/v2","templateId":"3001","versionNo":1,"status":"PUBLISHED",
       "definitionHash":"5cef487fb07511bd85eae9b4d2affbe1c28a730897cb1778e3d919af48181aa8",
       "profile":{"type":"EXAM","requiredComponents":["GLOBAL","BODY","PAGE_NUMBER"],"bodyDepth":1},
       "fieldSchema":[
         {"key":"subtitle","scope":"DOCUMENT","type":"STRING","required":false},
         {"key":"studentFields","scope":"DOCUMENT","type":"STRING_LIST","required":false,"default":["姓名","日期"]}],
       "components":[
         {"kind":"GLOBAL","enabled":true,"config":{
           "page":{"paper":"A4","orientation":"PORTRAIT","marginMm":{"top":18,"right":18,"bottom":18,"left":18}},
           "title":{"align":"CENTER","fontSizePt":20},
           "subtitle":{"fieldRef":"document.subtitle","align":"CENTER","fontSizePt":12},
           "pagination":{"longQuestion":"SPLIT_AT_SAFE_BOUNDARY","blankSpace":"COMPACT_WITH_LIMIT","minQuestionGapMm":4}}},
         {"kind":"BODY","enabled":true,"order":10,"config":{"slot":"sections","sectionHeading":"WHEN_NAMED",
           "questionNumbering":"CONTINUOUS","studentFields":{"fieldRef":"document.studentFields"}}},
         {"kind":"HEADER","enabled":true,"scope":"ALL","config":{"anchor":"TOP_CENTER","text":"玉米资料库","fontSizePt":9}},
         {"kind":"FOOTER","enabled":true,"scope":"ALL","config":{"anchor":"BOTTOM_LEFT","text":"试卷","fontSizePt":9}},
         {"kind":"PAGE_NUMBER","enabled":true,"scope":"ALL","config":{"anchor":"BOTTOM_CENTER",
           "format":"第 {page} 页 / 共 {pages} 页","startAt":1,"fontSizePt":9}}]}
      """;

    @Test
    void agreesWithNo157CanonicalHashAndRequiresExactPublishedVersion() {
        var expected = KbTemplateV2Contract.parse(EXAM);
        assertEquals("5cef487fb07511bd85eae9b4d2affbe1c28a730897cb1778e3d919af48181aa8", expected.definitionHash());
        var stored = version(expected, "PUBLISHED");
        var published = KbTemplateV2Contract.requirePublished(stored, 3001L, 1, expected.definitionHash(), "EXAM");
        assertEquals(expected.body(), published.body());
        assertEquals(409, assertThrows(ServiceException.class,
                () -> KbTemplateV2Contract.requirePublished(stored, 3001L, 2, expected.definitionHash(), "EXAM")).getCode());
        assertEquals(409, assertThrows(ServiceException.class,
                () -> KbTemplateV2Contract.requirePublished(stored, 3001L, 1, expected.definitionHash(), "TOPIC")).getCode());
        stored.setStatus("DRAFT");
        assertEquals(409, assertThrows(ServiceException.class,
                () -> KbTemplateV2Contract.requirePublished(stored, 3001L, 1, expected.definitionHash(), "EXAM")).getCode());
    }

    @Test
    void validatesProfileComponentsAndFieldReferences() {
        ObjectNode body = body("WORKBOOK");
        assertTrue(assertThrows(ServiceException.class, () -> KbTemplateV2Contract.validate(body))
                .getMessage().contains("tocRule"));
        var profile = (ObjectNode) body.get("profile");
        profile.putObject("tocRule").put("mode", "TWO_PASS");
        var required = (ArrayNode) profile.get("requiredComponents");
        var components = (ArrayNode) body.get("components");
        for (String component : List.of("COVER", "TOC", "ENDING")) {
            required.add(component);
            components.addObject().put("kind", component).put("enabled", true)
                    .put("order", required.size()).putObject("config");
        }
        assertEquals("WORKBOOK", KbTemplateV2Contract.validate(body).profileType());
        assertEquals("TOPIC", KbTemplateV2Contract.validate(body("TOPIC")).profileType());
        ((ObjectNode) components.get(5)).put("scope", "ALL");
        assertTrue(assertThrows(ServiceException.class, () -> KbTemplateV2Contract.validate(body))
                .getMessage().contains("scope"));

        var exam = body("EXAM");
        ((ObjectNode) exam.at("/components/0/config/subtitle")).put("fieldRef", "document.studentFields");
        assertTrue(assertThrows(ServiceException.class, () -> KbTemplateV2Contract.validate(exam))
                .getMessage().contains("TEMPLATE_FIELD_SCHEMA_INVALID"));
    }

    @Test
    void resolvesDailyCohortsAndUsesExplicitNodeDateBeforeDerivation() throws Exception {
        var daily = body("DAILY_CHECKIN");
        var fields = (ArrayNode) daily.get("fieldSchema");
        fields.addObject().put("key", "startDate").put("scope", "DOCUMENT").put("type", "DATE").put("required", true);
        var date = fields.addObject().put("key", "date").put("scope", "NODE").put("type", "DATE").put("required", true);
        date.putArray("nodeLevels").add("DAY");
        date.putObject("derive").put("kind", "DAY_DATE").put("from", "startDate");
        var definition = KbTemplateV2Contract.validate(daily);
        JsonNode nodes = JSON.readTree("""
            [{"nodeId":"root","level":"ROOT"}, {"nodeId":"d1","level":"DAY","dayNumber":1},
             {"nodeId":"d2","level":"DAY","dayNumber":2}, {"nodeId":"d3","level":"DAY","dayNumber":3}]
            """);
        var first = KbTemplateV2Contract.resolveParameters(definition, JSON.readTree("""
            {"document":{"startDate":"2028-02-28","subtitle":"第 1 期"},"nodes":{"d3":{"date":"2028-03-04"}}}
            """), nodes);
        var second = KbTemplateV2Contract.resolveParameters(definition, JSON.readTree("""
            {"document":{"startDate":"2028-03-01","subtitle":"第 2 期"}}
            """), nodes);
        assertEquals("2028-02-29", first.at("/nodes/d2/date").asText());
        assertEquals("2028-03-04", first.at("/nodes/d3/date").asText());
        assertEquals("2028-03-03", second.at("/nodes/d3/date").asText());
        assertEquals("姓名", first.at("/document/studentFields/0").asText());
        assertFalse(first.path("nodes").has("root"));
        for (String invalid : List.of("""
                {"document":{"startDate":"2027-02-29"}}
                """, """
                {"document":{"startDate":"2028-02-29","title":"禁止覆盖"}}
                """, """
                {"document":{"startDate":"2028-02-29"},"nodes":{"root":{"date":"2028-02-29"}}}
                """, """
                {"document":{"startDate":"2028-02-29"},"nodes":{"missing":{"date":"2028-02-29"}}}
                """)) {
            JsonNode input = JSON.readTree(invalid);
            assertTrue(assertThrows(ServiceException.class,
                    () -> KbTemplateV2Contract.resolveParameters(definition, input, nodes)).getMessage()
                    .contains("TEMPLATE_PARAMETER_INVALID"));
        }
    }

    @Test
    void validatesPublishHashBeforeUpdatingDraftState() {
        var definition = KbTemplateV2Contract.parse(EXAM);
        var draft = version(definition, "DRAFT");
        draft.setId(22L);
        draft.setRowVersion(1L);
        draft.setFieldSchemaJson("[]");
        draft.setDefaultValuesJson("{}");
        draft.setDefinitionJson("{}");
        var directory = new KbExperience();
        directory.setExperienceType("LAYOUT");
        var mapper = mock(KbLayoutMapper.class);
        when(mapper.lockVersion(22L)).thenReturn(draft);
        when(mapper.version(22L)).thenReturn(draft);
        when(mapper.experience(3001L)).thenReturn(directory);
        when(mapper.publishVersion(draft)).thenReturn(1);
        var service = new KbExperienceServiceImpl(mapper, mock(IKbAssetService.class),
                mock(KnowledgeDictionary.class), mock(KbExperienceApplicabilityService.class), mock(KbExperienceProductBindingMapper.class));
        assertEquals(409, assertThrows(ServiceException.class,
                () -> service.publish(22L, 1L, "admin-test", "x")).getCode());
        verify(mapper, never()).publishVersion(any());
        service.publish(22L, 1L, "admin-test", definition.definitionHash());
        verify(mapper).publishVersion(draft);
    }

    @Test
    void bindsPublishedImagesToAnExactAssetIdentity() {
        var body = body("EXAM");
        ((ObjectNode) body.at("/components/2/config")).put("resourceKey", "header-image");
        body.putArray("resources").addObject().put("resourceKey", "header-image").put("assetId", "42")
                .put("sha256", "a".repeat(64));
        var definition = KbTemplateV2Contract.validate(body);
        var asset = new KbLayoutAsset();
        asset.setAssetId(42L);
        asset.setResourceKey("header-image");
        asset.setSha256("a".repeat(64));
        var stored = version(definition, "PUBLISHED");
        stored.setAssets(List.of(asset));
        assertDoesNotThrow(() -> KbTemplateV2Contract.requirePublished(
                stored, 3001L, 1, definition.definitionHash(), "EXAM"));
        asset.setSha256("b".repeat(64));
        var changed = assertThrows(ServiceException.class, () -> KbTemplateV2Contract.requirePublished(
                stored, 3001L, 1, definition.definitionHash(), "EXAM"));
        assertEquals(409, changed.getCode());
        assertTrue(changed.getMessage().contains("resources.header-image"));
    }

    @Test
    void replaysV2DraftCreateWithOriginalKeyAndPrecondition() {
        var mapper = mock(KbLayoutMapper.class);
        var applicability = mock(KbExperienceApplicabilityService.class);
        when(applicability.normalize(null)).thenReturn(List.of());
        var directory = new KbExperience();
        directory.setExperienceType("LAYOUT");
        when(mapper.lockExperience(3001L)).thenReturn(directory);
        when(mapper.nextVersion(3001L)).thenReturn(1);
        var definition = KbTemplateV2Contract.parse(EXAM);
        doAnswer(invocation -> {
            KbExperienceVersion saved = invocation.getArgument(0);
            saved.setId(22L);
            saved.setStatus("DRAFT");
            when(mapper.findVersionBySaveKey(3001L, "admin-test", "save-22")).thenReturn(saved);
            when(mapper.version(22L)).thenReturn(saved);
            return 1;
        }).when(mapper).insertVersion(any());
        var service = new KbExperienceServiceImpl(mapper, mock(IKbAssetService.class),
                mock(KnowledgeDictionary.class), applicability, mock(KbExperienceProductBindingMapper.class));
        try (var security = mockStatic(SecurityUtils.class)) {
            security.when(SecurityUtils::getUsername).thenReturn("admin-test");
            KbExperienceVersion first = service.createVersion(3001L, createRequest(definition));
            assertEquals(22L, first.getId());
            assertEquals(1, first.getVersionNo());
            assertFalse(first.getV2Definition().containsKey("_saveKey"));
            assertEquals(22L, service.createVersion(3001L, createRequest(definition)).getId());
            var changed = createRequest(definition);
            changed.setChangeNote("不同请求");
            assertEquals(409, assertThrows(ServiceException.class,
                    () -> service.createVersion(3001L, changed)).getCode());
        }
        verify(mapper, times(1)).insertVersion(any());
    }

    private static KbExperienceVersion createRequest(KbTemplateV2Contract.Definition definition) {
        var version = version(definition, null);
        version.setExpectedVersionNo(0);
        version.setIdempotencyKey("save-22");
        return version;
    }

    private static ObjectNode body(String type) {
        ObjectNode body = (ObjectNode) KbTemplateV2Contract.parse(EXAM).body();
        ((ObjectNode) body.path("profile")).put("type", type);
        return body;
    }

    private static KbExperienceVersion version(KbTemplateV2Contract.Definition definition, String status) {
        var version = new KbExperienceVersion();
        version.setExperienceId(3001L);
        version.setVersionNo(1);
        version.setStatus(status);
        version.setSchemaVersion(KbTemplateV2Contract.SCHEMA);
        version.setDefinitionHash(definition.definitionHash());
        version.setV2DefinitionJson(definition.body().toString());
        return version;
    }
}
