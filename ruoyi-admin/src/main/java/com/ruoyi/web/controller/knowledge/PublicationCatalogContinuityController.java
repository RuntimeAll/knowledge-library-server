package com.ruoyi.web.controller.knowledge;

import com.ruoyi.common.annotation.Log;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.enums.BusinessType;
import com.ruoyi.knowledge.publication.PublicationCatalogContinuity;
import com.ruoyi.web.core.docs.CoreApi;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/knowledge/publications/{id}/catalog-continuity")
public class PublicationCatalogContinuityController {
    private final PublicationCatalogContinuity continuity;

    public PublicationCatalogContinuityController(PublicationCatalogContinuity continuity) {
        this.continuity = continuity;
    }

    @PostMapping("/baseline")
    @PreAuthorize("@ss.hasPermi('knowledge:publication:check') && @ss.hasPermi('knowledge:publication:sale')")
    @Log(title = "发售教材迁挂基线", businessType = BusinessType.INSERT)
    @CoreApi(value = "publication.catalogContinuityBaseline", published = false,
            response = PublicationCatalogContinuity.Receipt.class)
    public AjaxResult begin(@PathVariable Long id, @Valid @RequestBody PublicationCatalogContinuity.Begin request) {
        return AjaxResult.success(continuity.begin(id, request));
    }

    @PostMapping("/confirm")
    @PreAuthorize("@ss.hasPermi('knowledge:publication:check') && @ss.hasPermi('knowledge:publication:sale')")
    @Log(title = "发售教材迁挂核验", businessType = BusinessType.INSERT)
    @CoreApi(value = "publication.catalogContinuityConfirm", published = false,
            response = PublicationCatalogContinuity.Receipt.class)
    public AjaxResult complete(@PathVariable Long id, @Valid @RequestBody PublicationCatalogContinuity.Complete request) {
        return AjaxResult.success(continuity.complete(id, request));
    }
}
