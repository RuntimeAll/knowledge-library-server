package com.ruoyi.knowledge.layout;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.mapper.KbExperienceApplicabilityMapper;
import com.ruoyi.knowledge.mapper.KbLayoutMapper;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.Test;

class KbExperienceApplicabilityTest {
    private final KbExperienceApplicabilityMapper combinations = mock(KbExperienceApplicabilityMapper.class);
    private final KbLayoutMapper layouts = mock(KbLayoutMapper.class);
    private final KbExperienceApplicabilityService service =
            new KbExperienceApplicabilityService(combinations, layouts);

    @Test
    void exactPairsDoNotCreateCrossProductPermissions() {
        readyVersion();
        when(combinations.listForVersions(List.of(7L))).thenReturn(List.of(
                row(7L, "PRACTICE", "STANDARD"), row(7L, "VARIANT", "DAILY")));
        var allowed = service.requireApplicable(7L, "PRACTICE", "STANDARD");
        assertEquals("unchanged-layout-hash", allowed.getDefinitionHash());
        assertEquals(2, allowed.getApplicability().size());
        assertNotNull(allowed.getApplicabilityHash());
        assertEquals(409, assertThrows(ServiceException.class,
                () -> service.requireApplicable(7L, "PRACTICE", "DAILY")).getCode());
    }

    @Test
    void unclassifiedLegacyVersionIsNotAutomaticallyApplicable() {
        readyVersion();
        when(combinations.listForVersions(List.of(7L))).thenReturn(List.of());
        assertEquals(409, assertThrows(ServiceException.class,
                () -> service.requireApplicable(7L, "VARIANT", "STANDARD")).getCode());
    }

    @Test
    void disabledOrUnpublishedVersionCannotEnterTask() {
        var version = readyVersion();
        version.setStatus("DRAFT");
        assertEquals(409, assertThrows(ServiceException.class,
                () -> service.requireApplicable(7L, "PRACTICE", "STANDARD")).getCode());
        verifyNoInteractions(combinations);
    }

    @Test
    void duplicateInvalidAndUnboundedCombinationsAreRejected() {
        var one = new KbExperienceApplicability("PRACTICE", "STANDARD");
        assertThrows(ServiceException.class, () -> service.normalize(List.of(one, one)));
        assertThrows(ServiceException.class, () -> service.normalize(
                List.of(new KbExperienceApplicability(null, "STANDARD"))));
        assertThrows(ServiceException.class, () -> service.normalize(
                List.of(new KbExperienceApplicability("PRACTICE", "all:*"))));
        assertThrows(ServiceException.class, () -> service.normalize(
                java.util.Collections.nCopies(101, one)));
    }

    @Test
    void classificationHashIsOrderStableAndSeparateFromDefinition() {
        var practice = new KbExperienceApplicability("PRACTICE", "STANDARD");
        var variant = new KbExperienceApplicability("VARIANT", "STANDARD");
        assertEquals(KbExperienceApplicabilityService.hash(service.normalize(List.of(practice, variant))),
                KbExperienceApplicabilityService.hash(service.normalize(List.of(variant, practice))));
        assertNotEquals(KbExperienceApplicabilityService.hash(service.normalize(List.of(practice))),
                KbExperienceApplicabilityService.hash(service.normalize(List.of(variant))));
    }

    @Test
    void batchedOptionsAttachUsesOneBoundedAssociationQuery() {
        var first = new KbExperienceVersion(); first.setId(7L);
        var second = new KbExperienceVersion(); second.setId(8L);
        when(combinations.options("PRACTICE", "STANDARD")).thenReturn(List.of(first, second));
        when(combinations.listForVersions(List.of(7L, 8L))).thenReturn(
                List.of(row(7L, "PRACTICE", "STANDARD")));
        var output = service.options("PRACTICE", "STANDARD");
        assertEquals(1, output.get(0).getApplicability().size());
        assertTrue(output.get(1).getApplicability().isEmpty());
        verify(combinations, times(1)).listForVersions(List.of(7L, 8L));
    }

    @Test
    void mapperFiltersExactPairAndProtectsEmptyIdList() throws Exception {
        var configuration = new Configuration();
        String resource = "mapper/knowledge/KbExperienceApplicabilityMapper.xml";
        try (var stream = getClass().getClassLoader().getResourceAsStream(resource)) {
            new XMLMapperBuilder(stream, configuration, resource, configuration.getSqlFragments()).parse();
        }
        String prefix = "com.ruoyi.knowledge.mapper.KbExperienceApplicabilityMapper.";
        String sql = configuration.getMappedStatement(prefix + "options")
                .getBoundSql(Map.of("taskType", "PRACTICE", "exerciseTypeCode", "STANDARD")).getSql();
        assertTrue(sql.contains("a.task_type=? AND a.exercise_type_code=?"));
        assertTrue(sql.contains("v.status='PUBLISHED' AND e.status='ACTIVE'"));
        assertTrue(sql.contains("LIMIT 200"));
        assertTrue(sql.contains("v.schema_version"));
        assertTrue(configuration.getResultMap(prefix + "option").getResultMappings().stream()
                .anyMatch(mapping -> "schemaVersion".equals(mapping.getProperty())));
        assertTrue(configuration.getMappedStatement(prefix + "listForVersions")
                .getBoundSql(Map.of("versionIds", List.of())).getSql().contains("WHERE 1=0"));
    }

    @Test
    void allNineTaskTypesUseTheSameWriteReadAndApplicabilityBoundary() {
        var version = readyVersion();
        for (String type : List.of("PRACTICE", "VARIANT", "INTAKE", "ERROR_COLLECTION",
                "GRADING", "COURSEWARE", "KNOWLEDGE", "LESSON_PLAN", "ADHOC")) {
            var values = List.of(row(7L, type, "STANDARD"));
            assertEquals(1, service.normalize(values).size());
            when(combinations.options(type, "STANDARD")).thenReturn(List.of(version));
            when(combinations.listForVersions(List.of(7L))).thenReturn(values);
            assertEquals(type, service.options(type, "STANDARD").get(0).getApplicability().get(0).getTaskType());
            assertEquals(type, service.requireApplicable(7L, type, "STANDARD")
                    .getApplicability().get(0).getTaskType());
        }
        for (String alias : List.of("UNKNOWN", "DAILY", "RECORD")) {
            assertThrows(ServiceException.class, () -> service.options(alias, "STANDARD"));
            assertThrows(ServiceException.class,
                    () -> service.normalize(List.of(new KbExperienceApplicability(alias, "STANDARD"))));
            assertThrows(ServiceException.class,
                    () -> service.requireApplicable(7L, alias, "STANDARD"));
        }
        assertThrows(ServiceException.class, () -> service.options("GRADING", null));
        verify(combinations, never()).deleteForVersion(anyLong());
        verify(combinations, never()).insert(any());
    }

    private KbExperienceVersion readyVersion() {
        var version = new KbExperienceVersion();
        version.setId(7L); version.setExperienceId(2L); version.setStatus("PUBLISHED");
        version.setFieldSchemaJson("[]"); version.setDefaultValuesJson("{}");
        version.setDefinitionJson("{}"); version.setDefinitionHash("unchanged-layout-hash");
        var experience = new KbExperience(); experience.setStatus("ACTIVE");
        when(layouts.version(7L)).thenReturn(version);
        when(layouts.lockExperience(2L)).thenReturn(experience);
        when(layouts.lockVersion(7L)).thenReturn(version);
        when(layouts.versionAssets(7L)).thenReturn(List.of());
        return version;
    }

    private KbExperienceApplicability row(Long id, String task, String exercise) {
        var value = new KbExperienceApplicability(task, exercise); value.setVersionId(id); return value;
    }
}
