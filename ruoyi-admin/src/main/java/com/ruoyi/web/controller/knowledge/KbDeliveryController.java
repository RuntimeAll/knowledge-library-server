package com.ruoyi.web.controller.knowledge;

import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.utils.SecurityUtils;
import com.ruoyi.knowledge.delivery.DeliveryQuery;
import com.ruoyi.knowledge.delivery.DeliveryService;
import com.ruoyi.knowledge.delivery.DeliveryView.Access;
import com.ruoyi.web.core.docs.CoreApi;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/knowledge/product")
public class KbDeliveryController {
    private final DeliveryService service;

    public KbDeliveryController(DeliveryService service) { this.service = service; }

    @GetMapping("/{id}/delivery")
    @CoreApi(value = "product.delivery", response = com.ruoyi.knowledge.delivery.DeliveryView.class,
            published = false, queryFields = {"versionNo", "assetId", "sha256", "workId", "versionId", "memberId"})
    @PreAuthorize("@ss.hasPermi('knowledge:product:query')")
    public AjaxResult delivery(@PathVariable String id, @RequestParam MultiValueMap<String, String> fields) {
        var permissions = new Access(SecurityUtils.hasPermi("knowledge:experience:query"),
                SecurityUtils.hasPermi("knowledge:question:query"), SecurityUtils.hasPermi("knowledge:material:query"),
                SecurityUtils.hasPermi("knowledge:asset:query"), SecurityUtils.hasPermi("knowledge:asset:download"));
        return AjaxResult.success(service.read(DeliveryQuery.parse(id, fields), permissions));
    }
}
