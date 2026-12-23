package com.ruoyi.web.controller.knowledge;

import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.composition.KbPaperQuestionScopeService;
import com.ruoyi.knowledge.composition.KbPaperQuestionScopeService.Query;
import org.springframework.context.annotation.Profile;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Set;

@RestController
@Profile({"task-center-local", "knowledge-v2"})
public class KbPaperQuestionScopeController {
    private static final Set<String> FIELDS = Set.of("slotId", "partKey", "questionId", "rowVersion",
            "contentRevisionId", "contentHash");
    private final KbPaperQuestionScopeService scopes;

    public KbPaperQuestionScopeController(KbPaperQuestionScopeService scopes) {
        this.scopes = scopes;
    }

    @GetMapping("/knowledge/material/{id}/versions/{version}/question-scope")
    @PreAuthorize("@ss.hasPermi('knowledge:material:query') and @ss.hasPermi('knowledge:question:query')")
    public AjaxResult read(@PathVariable long id, @PathVariable int version,
                           @RequestParam MultiValueMap<String, String> params) {
        // An unknown or repeated key must not silently widen a part request to the whole question.
        if (!FIELDS.containsAll(params.keySet()) || params.values().stream().anyMatch(v -> v.size() != 1)) {
            throw new ServiceException("题位核验参数未知或重复", 400);
        }
        var query = new Query(params.getFirst("slotId"), params.getFirst("partKey"), params.getFirst("questionId"),
                params.getFirst("rowVersion"), params.getFirst("contentRevisionId"), params.getFirst("contentHash"));
        return AjaxResult.success(scopes.read(id, version, query));
    }
}
