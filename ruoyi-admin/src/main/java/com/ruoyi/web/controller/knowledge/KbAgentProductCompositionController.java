package com.ruoyi.web.controller.knowledge;

import com.ruoyi.common.annotation.Log;
import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.enums.BusinessType;
import com.ruoyi.knowledge.dto.KbAgentProductCompositionRequest;
import com.ruoyi.knowledge.productlibrary.AgentProductCompositionService;
import com.ruoyi.knowledge.productlibrary.ProductLibraryModels.VersionView;
import com.ruoyi.web.core.docs.CoreApi;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/knowledge/agent/product-composition")
public class KbAgentProductCompositionController extends BaseController {
    private final AgentProductCompositionService service;

    public KbAgentProductCompositionController(AgentProductCompositionService service) {
        this.service = service;
    }

    @PostMapping
    @PreAuthorize("@ss.hasPermi('knowledge:product:add') and @ss.hasPermi('knowledge:product:edit') and @ss.hasPermi('knowledge:product:query')")
    @Log(title = "Agent完整成品配套", businessType = BusinessType.INSERT, isSaveRequestData = false)
    @CoreApi(value = "product.archiveComposition", response = VersionView.class, published = false)
    public AjaxResult archive(@Valid @RequestBody KbAgentProductCompositionRequest request) {
        return success(service.archive(request, getUsername()));
    }

    @GetMapping("/by-key")
    @PreAuthorize("@ss.hasPermi('knowledge:product:query')")
    @CoreApi(value = "product.findComposition", response = VersionView.class, published = false,
            queryFields = {"externalKey"})
    public AjaxResult find(@RequestParam String externalKey) {
        return success(service.find(externalKey, getUsername()));
    }
}
