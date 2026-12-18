package com.ruoyi.web.controller.knowledge;

import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.knowledge.composition.KbPaperOriginService;
import com.ruoyi.knowledge.composition.KbPaperOccurrenceCompletion;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.context.annotation.Profile;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile({"task-center-local", "knowledge-v2"})
@RequestMapping("/knowledge/material")
public class KbPaperOriginController extends BaseController {
    private final KbPaperOriginService origins;

    private final KbPaperOccurrenceCompletion completion;
    public KbPaperOriginController(KbPaperOriginService origins, KbPaperOccurrenceCompletion completion) {
        this.completion = completion;
        this.origins = origins;
    }

    @GetMapping("/{id}/versions/{version}/origin")
    @PreAuthorize("@ss.hasPermi('knowledge:material:query') and @ss.hasPermi('knowledge:source:query') "
            + "and @ss.hasPermi('knowledge:question:query')")
    public AjaxResult read(@PathVariable long id, @PathVariable int version) {
        return success(origins.read(id, version));
    }

    @PostMapping("/{id}/versions/{version}/origin/supplement")
    @PreAuthorize("@ss.hasPermi('knowledge:material:query') and @ss.hasPermi('knowledge:source:query') "
            + "and @ss.hasPermi('knowledge:source:edit')")
    public AjaxResult supplement(@PathVariable long id, @PathVariable int version,
            @RequestBody KbPaperOccurrenceCompletion.Supplement request) {
        return success(completion.supplement(id,version,request,getUsername()));
    }
}
