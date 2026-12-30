package com.ruoyi.web.controller.knowledge;

import com.ruoyi.common.annotation.Log;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.enums.BusinessType;
import com.ruoyi.knowledge.growth.GrowthPermit;
import com.ruoyi.knowledge.personalquestion.PersonalTeachingService;
import com.ruoyi.knowledge.personalquestion.PersonalTeachingService.Result;
import com.ruoyi.web.core.docs.CoreApi;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/** Private teaching linkage only. No generic administrator route to a teacher's questions. */
@RestController
@RequestMapping("/knowledge/personal-question")
@PreAuthorize("@ss.hasPermi('knowledge:question:list') and @ss.hasPermi('knowledge:question:query')")
public class KbPersonalTeachingController {
    private final PersonalTeachingService service;

    public KbPersonalTeachingController(PersonalTeachingService service) {
        this.service = service;
    }

    @GetMapping("/{id}/teaching")
    @CoreApi(value = "personalQuestion.teachingGet", response = Result.class, published = false)
    public AjaxResult get(@PathVariable long id) {
        return AjaxResult.success(service.inspect(id));
    }

    @PostMapping("/{id}/teaching")
    @Log(title = "个人题教学关联", businessType = BusinessType.UPDATE, isSaveRequestData = false,
            isSaveResponseData = false)
    @CoreApi(value = "personalQuestion.teachingApply", response = Result.class, published = false)
    public AjaxResult apply(@PathVariable long id, @RequestBody JsonNode body) {
        return AjaxResult.success(service.apply(id, GrowthPermit.verify(body, "link")));
    }
}
