package com.ruoyi.web.controller.knowledge;

import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.knowledge.growth.GrowthReview;
import org.springframework.context.annotation.Profile;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@RestController
@Profile({"task-center-local", "knowledge-v2"})
@RequestMapping("/knowledge/question/teaching/growth")
public class KbGrowthController {
    private static final String READ="@ss.hasPermi('knowledge:question:query') and @ss.hasPermi('knowledge:kp:query') "
            + "and @ss.hasPermi('knowledge:question:approve') and @ss.hasPermi('knowledge:question:edit')";
    private final GrowthReview service;
    public KbGrowthController(GrowthReview service) {
        this.service = service;
    }

    @GetMapping("/catalogue")
    @PreAuthorize(READ)
    public AjaxResult catalogue(@RequestParam String subject) {
        return AjaxResult.success(service.catalogue(subject));
    }

    @PostMapping("/resolve")
    @PreAuthorize(READ + " and @ss.hasPermi('knowledge:kp:add') and @ss.hasPermi('knowledge:kp:edit')")
    public AjaxResult resolve(@RequestBody JsonNode body) {
        return AjaxResult.success(service.apply(body));
    }
}
