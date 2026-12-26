package com.ruoyi.web.controller.knowledge;

import com.ruoyi.common.utils.SecurityUtils;
import com.ruoyi.knowledge.delivery.DeliveryEvidenceAttachment;
import com.ruoyi.knowledge.delivery.DeliveryQuery;
import com.ruoyi.knowledge.delivery.DeliveryService;
import com.ruoyi.knowledge.delivery.DeliveryView;
import com.ruoyi.knowledge.dto.KbAgentProductRequest;
import com.ruoyi.web.core.docs.CoreApi;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;

class KbDeliveryControllerTest {
    @Test
    void existingCoreSingleArchiveAndNewInternalReadHaveDistinctBoundaries() throws Exception {
        var read = KbDeliveryController.class.getMethod("delivery", String.class, MultiValueMap.class);
        assertEquals("/{id}/delivery", read.getAnnotation(GetMapping.class).value()[0]);
        assertEquals("@ss.hasPermi('knowledge:product:query')", read.getAnnotation(PreAuthorize.class).value());
        assertEquals("product.delivery", read.getAnnotation(CoreApi.class).value());
        assertFalse(read.getAnnotation(CoreApi.class).published());
        var write = KbAgentController.class.getMethod("product", KbAgentProductRequest.class);
        assertEquals("product.archive", write.getAnnotation(CoreApi.class).value());
        String permissions = write.getAnnotation(PreAuthorize.class).value();
        var patch = KbDeliveryController.class.getMethod("attach", String.class, DeliveryEvidenceAttachment.Request.class);
        assertEquals("/{id}/delivery-evidence", patch.getAnnotation(PostMapping.class).value()[0]);
        assertEquals("product.attachDeliveryEvidence", patch.getAnnotation(CoreApi.class).value());
        assertFalse(patch.getAnnotation(CoreApi.class).published());
        assertEquals(permissions, patch.getAnnotation(PreAuthorize.class).value());
        assertTrue(permissions.contains("knowledge:product:add") && permissions.contains("knowledge:product:query"));
    }

    @Test
    void scopedPermissionsComeFromTheAuthenticatedAccount() {
        var service = mock(DeliveryService.class);
        var controller = new KbDeliveryController(service, mock(DeliveryEvidenceAttachment.class));
        var query = new LinkedMultiValueMap<String, String>();
        query.add("versionNo", "2");
        query.add("assetId", "888");
        try (var security = mockStatic(SecurityUtils.class)) {
            security.when(() -> SecurityUtils.hasPermi("knowledge:question:query")).thenReturn(true);
            security.when(() -> SecurityUtils.hasPermi("knowledge:asset:download")).thenReturn(true);
            controller.delivery("777", query);
            verify(service).read(new DeliveryQuery(777, 2, "888", null, null, null, null),
                    new DeliveryView.Access(false, true, false, false, true));
        }
    }
}
