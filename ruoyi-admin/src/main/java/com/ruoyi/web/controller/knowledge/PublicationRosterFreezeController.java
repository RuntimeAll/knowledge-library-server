package com.ruoyi.web.controller.knowledge;

import com.ruoyi.common.annotation.Log;
import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.enums.BusinessType;
import com.ruoyi.knowledge.publication.PublicationRosterFreeze;
import com.ruoyi.web.core.docs.CoreApi;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/knowledge/publications/{id}/freeze-roster")
public class PublicationRosterFreezeController extends BaseController {
    private final PublicationRosterFreeze service;

    public PublicationRosterFreezeController(PublicationRosterFreeze service) {
        this.service = service;
    }

    @PreAuthorize("@ss.hasPermi('knowledge:product:edit') and @ss.hasPermi('knowledge:publication:sale')")
    @PostMapping
    @Log(title = "已售成品题单冻结", businessType = BusinessType.UPDATE, isSaveRequestData = false)
    @CoreApi(value = "publication.freezeRoster", response = PublicationRosterFreeze.Receipt.class, published = false)
    public AjaxResult freeze(@PathVariable Long id, @Valid @RequestBody PublicationRosterFreeze.Request request) {
        return success(service.freeze(id, request));
    }
}
