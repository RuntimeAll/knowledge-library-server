package com.ruoyi.knowledge.layout;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.common.core.domain.entity.SysUser;
import com.ruoyi.common.core.domain.model.LoginUser;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.mapper.KbExperienceApplicabilityMapper;
import com.ruoyi.knowledge.mapper.KbExperienceProductBindingMapper;
import com.ruoyi.knowledge.mapper.KbLayoutMapper;
import com.ruoyi.knowledge.service.impl.KnowledgeDictionary;
import com.ruoyi.knowledge.storage.IKbAssetService;
import com.ruoyi.knowledge.storage.domain.KbAsset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import tools.jackson.databind.json.JsonMapper;

class KbSourceTemplateTest {
    static KbExperienceVersion sourceTemplate() {
        var version = KbLayoutProtocolTest.template();
        version.setSchemaVersion("kb-source-template/v1");
        var definition = new KbTemplateDefinition();
        var source = new KbTemplateSource();
        source.setEntryResourceKey("entry");
        source.setManifestResourceKey("manifest");
        source.setInstructionResourceKey("instructions");
        source.setOutputFormats(List.of("HTML", "PDF"));
        definition.setSource(source);
        version.setDefinition(definition);
        version.setApplicability(List.of(new KbExperienceApplicability("COURSEWARE", "STANDARD")));
        version.setAssets(List.of(asset("entry", 11L), asset("manifest", 12L), asset("instructions", 13L)));
        return version;
    }

    private static KbLayoutAsset asset(String key, Long id) {
        var value = new KbLayoutAsset();
        value.setResourceKey(key); value.setAssetId(id);
        return value;
    }

    @AfterEach
    void clearUser() { SecurityContextHolder.clearContext(); }

    @Test
    void sourceRoundTripsWithoutApplyingPrintDefaultsOrExecutingMarkup() {
        var version = sourceTemplate();
        KbLayoutProtocol.template(version);
        String json = KbLayoutProtocol.json(version.getDefinition());
        assertEquals(Set.of("source"), JSON.parseObject(json).keySet());
        var decoded = JSON.parseObject(json, KbTemplateDefinition.class);
        assertEquals("entry", decoded.getSource().getEntryResourceKey());
        assertEquals(List.of("HTML", "PDF"), decoded.getSource().getOutputFormats());
        assertNull(decoded.getHtml());
        assertNull(decoded.getPage());
    }

    @Test
    void nativeDefinitionKeepsItsLegacySerializationWithoutNullSource() {
        var version = KbLayoutProtocolTest.template();
        KbLayoutProtocol.template(version);
        String serialized = KbLayoutProtocol.json(version.getDefinition());
        assertEquals(Set.of("html", "css", "page", "organization", "content"),
                JSON.parseObject(serialized).keySet());
        assertFalse(JsonMapper.builder().build().writeValueAsString(version.getDefinition()).contains("source"));
        String legacy = "{\"content\":{\"imageMaxWidthPercent\":100.0,\"optionColumns\":1,"
                + "\"optionLayout\":\"FIXED\",\"showAnalysis\":false},"
                + "\"css\":\"h1 { font-size:20pt; line-height:1.2 }\","
                + "\"html\":\"<h1 data-kb-field=\\\"title\\\"></h1><div data-kb-slot=\\\"sections\\\"></div>\","
                + "\"organization\":{\"answerOnlyContinuous\":false,\"dayPageBreak\":false,"
                + "\"numbering\":\"CONTINUOUS\",\"sectionPageBreak\":false},"
                + "\"page\":{\"answerSpaceMm\":16.0,\"columns\":1,\"fontFamily\":\"KBBody\","
                + "\"fontSizePt\":12.0,\"lineHeight\":1.5,\"marginBottomMm\":15.0,"
                + "\"marginLeftMm\":15.0,\"marginRightMm\":15.0,\"marginTopMm\":15.0,"
                + "\"orientation\":\"portrait\",\"questionGapMm\":5.0,\"size\":\"A4\"}}";
        assertEquals(legacy, serialized);
        assertEquals(KbLayoutProtocol.hash(JSON.parseObject(legacy)), KbLayoutProtocol.hash(version.getDefinition()));
    }

    @Test
    void sourceRejectsMixedProtocolsMissingClassificationAndUnknownFields() {
        var mixed = sourceTemplate(); mixed.getDefinition().setHtml("");
        assertThrows(ServiceException.class, () -> KbLayoutProtocol.template(mixed));
        var nativeVersion = KbLayoutProtocolTest.template();
        nativeVersion.getDefinition().setSource(new KbTemplateSource());
        assertThrows(ServiceException.class, () -> KbLayoutProtocol.template(nativeVersion));
        var unclassified = sourceTemplate(); unclassified.setApplicability(List.of());
        assertThrows(ServiceException.class, () -> KbLayoutProtocol.template(unclassified));
        assertThrows(RuntimeException.class, () -> JsonMapper.builder().build().readValue(
                "{\"source\":{\"entryResourceKey\":\"entry\",\"unknown\":1}}", KbTemplateDefinition.class));
    }

    @Test
    void sourceOutputsFieldsAndResourceCountAreBounded() {
        for (List<String> formats : List.of(List.<String>of(), List.of("HTML", "HTML"), List.of("EXEC"))) {
            var version = sourceTemplate();
            version.getDefinition().getSource().setOutputFormats(formats);
            assertThrows(ServiceException.class, () -> KbLayoutProtocol.template(version));
        }
        var undeclared = sourceTemplate(); undeclared.setDefaultValues(JSONObject.of("missing", true));
        assertThrows(ServiceException.class, () -> KbLayoutProtocol.template(undeclared));
        var noTitle = sourceTemplate(); noTitle.getFieldSchema().get(0).setKey("heading");
        assertThrows(ServiceException.class, () -> KbLayoutProtocol.template(noTitle));
        var manyAssets = sourceTemplate();
        manyAssets.setAssets(java.util.Collections.nCopies(65, asset("entry", 11L)));
        assertThrows(ServiceException.class, () -> KbLayoutProtocol.template(manyAssets));
    }

    @Test
    void sourceAssetStorageUsesReadyIdentityAndNativeAssetsRemainImagesOnly() {
        var fixture = new Fixture();
        var version = sourceTemplate();
        fixture.save(version);
        assertEquals("TEMPLATE_SOURCE", version.getAssets().get(0).getAssetRole());
        assertEquals("a".repeat(64), version.getAssets().get(0).getSha256());
        assertEquals("text/html", version.getAssets().get(0).getMimeType());
        assertTrue(version.getDefinitionJson().contains("\"source\""));
        assertNotNull(version.getDefinitionHash());
        verify(fixture.mapper, times(3)).insertVersionAsset(any());
        verify(fixture.assets, never()).openContent(any());

        fixture.experience.setExperienceType("LAYOUT");
        var nativeVersion = KbLayoutProtocolTest.template();
        nativeVersion.setAssets(List.of(asset("entry", 11L)));
        assertEquals(400, assertThrows(ServiceException.class, () -> fixture.save(nativeVersion)).getCode());
    }

    @Test
    void missingOrUnreadySourceAssetsCannotBeSavedAndTypeCannotBeDisguised() {
        var missing = new Fixture();
        var input = sourceTemplate(); input.getDefinition().getSource().setManifestResourceKey("absent");
        assertEquals(400, assertThrows(ServiceException.class, () -> missing.save(input)).getCode());
        verify(missing.mapper, never()).insertVersion(any());

        var unready = new Fixture();
        when(unready.assets.requireReady(12L)).thenThrow(new ServiceException("资产未就绪", 409));
        assertEquals(409, assertThrows(ServiceException.class, () -> unready.save(sourceTemplate())).getCode());
        verify(unready.mapper, never()).insertVersion(any());

        var disguised = new Fixture(); disguised.experience.setExperienceType("LAYOUT");
        assertEquals(400, assertThrows(ServiceException.class, () -> disguised.save(sourceTemplate())).getCode());
    }

    @Test
    void publishedSourceDefinitionCannotBeOverwrittenAndPublishDetectsChangedAssetIdentity() {
        var fixture = new Fixture();
        var version = sourceTemplate(); fixture.save(version);
        version.setStatus("PUBLISHED");
        when(fixture.mapper.lockVersion(7L)).thenReturn(version);
        assertEquals(409, assertThrows(ServiceException.class,
                () -> fixture.service.updateVersion(7L, version)).getCode());
        verify(fixture.mapper, never()).updateVersion(any());

        version.setStatus("DRAFT");
        var changed = new KbAsset(); changed.setContentType("application/json"); changed.setSha256("b".repeat(64));
        when(fixture.assets.requireReady(12L)).thenReturn(changed);
        assertEquals(409, assertThrows(ServiceException.class,
                () -> fixture.service.publish(7L, 1L, "tester")).getCode());
        verify(fixture.mapper, never()).publishVersion(any());
    }

    @Test
    void publishedSourceRetainsTheStoredDefinitionHashAndNeedsNoTypeDictionaryMigration() {
        var fixture = new Fixture();
        var version = sourceTemplate(); fixture.save(version);
        String hash = version.getDefinitionHash();
        when(fixture.mapper.lockVersion(7L)).thenReturn(version);
        when(fixture.mapper.publishVersion(any())).thenAnswer(call -> {
            version.setStatus("PUBLISHED"); return 1;
        });
        var published = fixture.service.publish(7L, 1L, "tester");
        assertEquals(hash, published.getDefinitionHash());
        assertEquals("PUBLISHED", published.getStatus());
        verify(fixture.assets, never()).openContent(any());

        var experience = fixture.experience;
        experience.setCode("source-test"); experience.setName("源模板"); experience.setStatus("ACTIVE");
        when(fixture.mapper.insertExperience(any())).thenReturn(1);
        fixture.service.create(experience);
        verify(fixture.dictionary, never()).validate(eq("kb_experience_type"), any(), any());
        verify(fixture.dictionary).validate("kb_experience_status", "ACTIVE", "经验状态");
    }

    private static class Fixture {
        final KbLayoutMapper mapper = mock(KbLayoutMapper.class);
        final IKbAssetService assets = mock(IKbAssetService.class);
        final KnowledgeDictionary dictionary = mock(KnowledgeDictionary.class);
        final KbExperienceApplicabilityMapper combinations = mock(KbExperienceApplicabilityMapper.class);
        final KbExperience experience = new KbExperience();
        final KbExperienceServiceImpl service;
        final List<KbLayoutAsset> savedAssets = new ArrayList<>();
        final List<KbExperienceApplicability> savedCombinations = new ArrayList<>();
        KbExperienceVersion saved;

        Fixture() {
            var user = new SysUser(); user.setUserId(42L); user.setUserName("tester");
            SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                    new LoginUser(42L, null, user, Set.of()), null, List.of()));
            experience.setId(2L); experience.setExperienceType("SOURCE_TEMPLATE"); experience.setStatus("ACTIVE");
            when(mapper.lockExperience(2L)).thenReturn(experience);
            when(mapper.experience(any())).thenReturn(experience);
            when(mapper.nextVersion(2L)).thenReturn(1);
            when(mapper.insertVersion(any())).thenAnswer(call -> {
                saved = call.getArgument(0); saved.setId(7L); saved.setStatus("DRAFT"); saved.setRowVersion(1L); return 1;
            });
            when(mapper.version(7L)).thenAnswer(call -> saved);
            when(mapper.versionAssets(7L)).thenReturn(savedAssets);
            when(combinations.listForVersions(List.of(7L))).thenReturn(savedCombinations);
            when(combinations.insert(any())).thenAnswer(call -> { savedCombinations.add(call.getArgument(0)); return 1; });
            when(combinations.deleteForVersion(anyLong())).thenAnswer(call -> { savedCombinations.clear(); return 1; });
            when(mapper.insertVersionAsset(any())).thenAnswer(call -> { savedAssets.add(call.getArgument(0)); return 1; });
            for (long id : List.of(11L, 12L, 13L)) {
                var stored = new KbAsset();
                stored.setContentType(id == 11L ? "text/html" : id == 12L ? "application/json" : "text/markdown");
                stored.setSha256("a".repeat(64));
                when(assets.requireReady(id)).thenReturn(stored);
            }
            service = new KbExperienceServiceImpl(mapper, assets, dictionary,
                    new KbExperienceApplicabilityService(combinations, mapper), mock(KbExperienceProductBindingMapper.class));
        }

        void save(KbExperienceVersion version) { service.createVersion(2L, version); }
    }
}
