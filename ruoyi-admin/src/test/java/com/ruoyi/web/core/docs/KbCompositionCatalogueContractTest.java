package com.ruoyi.web.core.docs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.composition.KbCompositionQuery;
import com.ruoyi.knowledge.mapper.KbCompositionCatalogMapper;
import com.ruoyi.web.controller.knowledge.KbCompositionController;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.media.Schema;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.mapping.ParameterMapping;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.Test;
import org.springframework.web.method.HandlerMethod;

class KbCompositionCatalogueContractTest {

    @Test
    void documentsTheOptionalTextbookFiltersAndAppliedMarker() throws Exception {
        var controller = new KbCompositionController(null, null, null);
        var method = KbCompositionController.class.getMethod("catalogue", String.class, String.class, String.class,
                String.class, String.class, String.class, String.class, int.class, int.class);
        var operation = new CoreApiDocumentation(new CoreApiContracts(), false)
                .customize(new Operation(), new HandlerMethod(controller, method));

        assertEquals("reference.compositionCatalogue", operation.getOperationId());
        for (String field : List.of("subject", "textbookVersion", "grade", "term")) {
            assertTrue(operation.getParameters().stream().anyMatch(parameter ->
                    field.equals(parameter.getName()) && !Boolean.TRUE.equals(parameter.getRequired())));
        }
        var envelope = operation.getResponses().get("200").getContent().get("application/json").getSchema();
        Schema<?> schema = (Schema<?>) envelope.getOneOf().get(0);
        assertTrue(schema.getProperties().containsKey("textbookFiltersApplied"));
        assertTrue(schema.getRequired().containsAll(List.of("rows", "total", "textbookFiltersApplied")));
    }

    @Test
    void bindsCanonicalGradeAndSourceFiltersWithoutChangingUnfilteredCatalogue() {
        var configuration = new Configuration();
        configuration.addMapper(KbCompositionCatalogMapper.class);
        var statement = configuration.getMappedStatement(KbCompositionCatalogMapper.class.getName() + ".list");
        var filters = new KbCompositionQuery.Filters(null, "EXAM", null, "MATH", "ZHEJIAO", "G7", "FIRST");
        assertEquals("七年级", filters.gradeLabel());
        assertTrue(filters.textbookFiltered());
        var filtered = statement.getBoundSql(Map.of("filters", filters));
        assertEquals(List.of("filters.type", "filters.subject", "filters.grade", "filters.gradeLabel", "filters.term",
                "filters.textbookVersion"), filtered.getParameterMappings().stream().map(ParameterMapping::getProperty).toList());
        assertTrue(filtered.getSql().contains("ref.material_id = m.id"));
        assertTrue(filtered.getSql().contains("o.status = 'CONFIRMED'"));

        var unfiltered = new KbCompositionQuery.Filters(null, "EXAM", null);
        assertFalse(unfiltered.textbookFiltered());
        assertFalse(statement.getBoundSql(Map.of("filters", unfiltered)).getSql().contains("kb_source_outline_scope"));
        assertThrows(ServiceException.class,
                () -> new KbCompositionQuery.Filters(null, "EXAM", null, null, null, "G0", "FIRST"));
        assertThrows(ServiceException.class,
                () -> new KbCompositionQuery.Filters(null, "EXAM", null, null, null, "G7", "THIRD"));
    }
}
