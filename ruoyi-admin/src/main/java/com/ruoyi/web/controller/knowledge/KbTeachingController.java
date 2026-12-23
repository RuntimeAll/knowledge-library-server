package com.ruoyi.web.controller.knowledge;

import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.utils.SecurityUtils;
import com.ruoyi.knowledge.search.TeachingEvidence;
import org.springframework.context.annotation.Profile;
import org.springframework.security.access.prepost.PreAuthorize;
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
    public AjaxResult methods(@RequestParam String subject,@RequestParam String keyword) {
        return AjaxResult.success(service.methods(subject,keyword));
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
