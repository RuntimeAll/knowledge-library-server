package com.ruoyi.web.controller.knowledge;

import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.knowledge.personalquestion.PersonalLayoutService;
import com.ruoyi.web.core.docs.CoreApi;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/knowledge/personal-question/layout")
@PreAuthorize("@ss.hasPermi('knowledge:question:list') and @ss.hasPermi('knowledge:question:query')")
public class PersonalLayoutController extends BaseController {
    private final PersonalLayoutService service;
    public PersonalLayoutController(PersonalLayoutService service) { this.service = service; }

    @PostMapping
    @CoreApi(value = "personalQuestion.layoutSave", response = PersonalLayoutService.Edition.class, published = false)
    public AjaxResult save(@RequestBody PersonalLayoutService.Request body) {
        return AjaxResult.error(410, "整版原稿仅保存在本地，请逐题录入个人题库");
    }

    @GetMapping
    @CoreApi(value = "personalQuestion.layoutGet", response = PersonalLayoutService.Edition.class, published = false,
            queryFields = {"sourceKey"})
    public AjaxResult get(@RequestParam String sourceKey) {
        return success(service.get(sourceKey));
    }
}
