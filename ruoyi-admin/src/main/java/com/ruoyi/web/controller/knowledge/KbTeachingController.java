package com.ruoyi.web.controller.knowledge;

import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.utils.SecurityUtils;
import com.ruoyi.knowledge.search.TeachingEvidence;
import org.springframework.context.annotation.Profile;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@Profile({"knowledge-v2","task-center-local"})
@RequestMapping("/knowledge/question/teaching")
public class KbTeachingController {
    private static final String READ="@ss.hasPermi('knowledge:question:query')";
    private static final String EDIT=" and @ss.hasPermi('knowledge:question:edit')";
    private static final String CHECK=" and @ss.hasPermi('knowledge:question:approve')";
    private static final String POINT=" and @ss.hasPermi('knowledge:kp:query') and @ss.hasPermi('knowledge:kp:edit')";
    private final TeachingEvidence service;

    public KbTeachingController(TeachingEvidence service) { this.service=service; }

    @GetMapping("/methods")
    @PreAuthorize(READ)
    public AjaxResult methods(@RequestParam MultiValueMap<String,String> inputs) {
        if (inputs.values().stream().anyMatch(values -> values.size() != 1)) {
            throw new com.ruoyi.common.exception.ServiceException("解法目录参数不能重复", 400);
        }
        var options = new java.util.LinkedHashMap<>(inputs.toSingleValueMap());
        String subject = options.remove("subject");
        String keyword = options.remove("keyword");
        String view = options.remove("view");
        if (view != null && (!"REVIEW".equals(view) || !SecurityUtils.hasPermi("knowledge:question:edit"))) {
            throw new com.ruoyi.common.exception.ServiceException("没有查看候选解法的权限", 403);
        }
        return AjaxResult.success(service.methods(subject, keyword, view != null, options));
    }

    @GetMapping("/examples")
    @PreAuthorize(READ + " and @ss.hasPermi('knowledge:question:list')")
    public AjaxResult examples(@RequestParam String subject, @RequestParam String methodCode,
                               @RequestParam(defaultValue = "0") String after,
                               @RequestParam(defaultValue = "20") int limit,
                               @RequestParam(defaultValue = "false") boolean includeOwnDraft) {
        if (includeOwnDraft && !SecurityUtils.hasPermi("knowledge:question:edit")) {
            throw new com.ruoyi.common.exception.ServiceException("不能查看草稿", 403);
        }
        String author = includeOwnDraft ? SecurityUtils.getUsername() : null;
        return AjaxResult.success(service.examples(subject, methodCode, after, limit, author));
    }

    @PostMapping("/methods")
    @PreAuthorize(READ+EDIT)
    public AjaxResult propose(@RequestBody Map<String,Object> input) {
        return AjaxResult.success(service.propose(input,SecurityUtils.getUsername()));
    }

    @PostMapping("/methods/{id}/review")
    @PreAuthorize(READ+CHECK)
    public AjaxResult review(@PathVariable String id,@RequestBody Map<String,Object> input) {
        return AjaxResult.success(service.review(id,input,SecurityUtils.getUsername()));
    }

    @PostMapping("/part-point")
    @PreAuthorize(READ+EDIT+CHECK+POINT+" and @ss.hasPermi('knowledge:question:list')")
    public AjaxResult link(@RequestBody Map<String,Object> input) {
        return AjaxResult.success(service.link(input,SecurityUtils.getUsername()));
    }

    @PostMapping("/alias/{type}/{id}/review")
    @PreAuthorize(READ+CHECK+" and ((#type=='METHOD'"+EDIT+") or (#type=='KP'"+POINT+"))")
    public AjaxResult alias(@PathVariable String type,@PathVariable String id,@RequestBody Map<String,Object> input) {
        return AjaxResult.success(service.alias(type,id,input,SecurityUtils.getUsername()));
    }
}
