package com.ruoyi.web.controller.knowledge;

import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.knowledge.clientpreference.ClientPreferenceModels;
import com.ruoyi.knowledge.clientpreference.ClientPreferenceService;
import com.ruoyi.web.core.docs.CoreApi;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/knowledge/client/preferences")
@PreAuthorize("isAuthenticated()")
public class KbClientPreferenceController extends BaseController {
    private final ClientPreferenceService service;
    public KbClientPreferenceController(ClientPreferenceService service) { this.service = service; }
    @GetMapping
    @CoreApi(value="clientPreference.get", response=ClientPreferenceModels.View.class, published=false)
    public AjaxResult get() { return success(service.get()); }
    @PutMapping
    @CoreApi(value="clientPreference.update", response=ClientPreferenceModels.View.class, published=false)
    public AjaxResult update(@Valid @RequestBody ClientPreferenceModels.Update body) { return success(service.update(body)); }
}
