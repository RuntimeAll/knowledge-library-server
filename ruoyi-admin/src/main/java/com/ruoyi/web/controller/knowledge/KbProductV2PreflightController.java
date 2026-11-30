package com.ruoyi.web.controller.knowledge;

import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.knowledge.layout.KbProductV2Preflight;
import com.ruoyi.knowledge.layout.KbRenderServiceImpl;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.context.annotation.Profile;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Profile({"task-center-local", "knowledge-v2"})
@RestController
@RequestMapping("/knowledge/render/v2")
public class KbProductV2PreflightController extends BaseController {
    private final KbProductV2Preflight preflight;
    private final KbRenderServiceImpl rendering;

    public KbProductV2PreflightController(KbProductV2Preflight preflight, KbRenderServiceImpl rendering) {
        this.preflight = preflight;
        this.rendering = rendering;
    }

    @PostMapping("/jobs")
    @PreAuthorize("@ss.hasPermi('knowledge:render:add')")
    public AjaxResult submit(@RequestBody KbProductV2Preflight.Request request,
                             @RequestHeader(value = "X-KB-Test-Run", required = false) String runId) {
        return success(rendering.submitV2(preflight, request, runId));
    }

    @PostMapping("/preflight")
    @PreAuthorize("@ss.hasPermi('knowledge:render:add')")
    public AjaxResult preflight(@RequestBody KbProductV2Preflight.Request request) {
        return success(preflight.validate(request));
    }
}
