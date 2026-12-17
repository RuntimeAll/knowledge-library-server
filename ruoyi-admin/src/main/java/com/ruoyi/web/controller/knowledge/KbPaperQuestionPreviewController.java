package com.ruoyi.web.controller.knowledge;

import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.knowledge.composition.KbPaperQuestionPreviewService;
import org.springframework.context.annotation.Profile;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile({"task-center-local", "knowledge-v2"})
public class KbPaperQuestionPreviewController {
    private final KbPaperQuestionPreviewService previews;

    public KbPaperQuestionPreviewController(KbPaperQuestionPreviewService previews) {
        this.previews = previews;
    }

    @GetMapping("/knowledge/material/{id}/versions/{version}/question-preview")
    @PreAuthorize("@ss.hasPermi('knowledge:material:query') and @ss.hasPermi('knowledge:question:list')")
    public AjaxResult read(@PathVariable long id, @PathVariable int version) {
        return AjaxResult.success(previews.read(id, version));
    }
}
