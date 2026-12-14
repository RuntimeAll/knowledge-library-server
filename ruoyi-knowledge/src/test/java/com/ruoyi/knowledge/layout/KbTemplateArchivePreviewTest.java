package com.ruoyi.knowledge.layout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.mapper.KbTemplateArchivePreviewMapper;
import java.util.HashMap;
import java.util.List;
import org.apache.ibatis.mapping.ParameterMapping;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.Test;

class KbTemplateArchivePreviewTest {
    @Test
    void exactProductFilterIncludesBothPrintedRolesAndBindsOnlyWhenRequested() {
        var configuration = new Configuration();
        configuration.addMapper(KbTemplateArchivePreviewMapper.class);
        var statement = configuration.getMappedStatement(KbTemplateArchivePreviewMapper.class.getName() + ".find");
        var params = new HashMap<String, Long>();
        params.put("experienceId", 39L);
        params.put("templateVersionId", 66L);
        var preferred = statement.getBoundSql(params);
        assertFalse(preferred.getSql().contains("AND p.id = ?"));
        assertTrue(preferred.getSql().contains("ORDER BY v.version_no DESC"));

        params.put("productId", 102L);
        var exact = statement.getBoundSql(params);
        assertTrue(exact.getSql().contains("AND p.id = ?"));
        assertTrue(exact.getSql().contains("'STUDENT', 'COMBINED', 'INLINE_ANSWER'"));
        assertEquals(List.of("experienceId", "templateVersionId", "productId"),
                exact.getParameterMappings().stream().map(ParameterMapping::getProperty).toList());
    }

    @Test
    void servicePreservesPreferredSampleAndAcceptsExactProduct() {
        var mapper = mock(KbTemplateArchivePreviewMapper.class);
        var service = new KbTemplateArchivePreviewService(mapper);
        service.find(39L, 66L);
        verify(mapper).find(39L, 66L, null);
        service.find(39L, 66L, 102L);
        verify(mapper).find(39L, 66L, 102L);
        assertEquals(400, assertThrows(ServiceException.class, () -> service.find(39L, 66L, 0L)).getCode());
    }
}
