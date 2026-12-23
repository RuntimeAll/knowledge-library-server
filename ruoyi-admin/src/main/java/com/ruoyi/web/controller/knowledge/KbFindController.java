package com.ruoyi.web.controller.knowledge;

import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.utils.SecurityUtils;
import com.ruoyi.knowledge.search.FindAliases;
import com.ruoyi.knowledge.search.QuestionFinder;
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
@RequestMapping("/knowledge/question/find")
@Profile({"task-center-local","knowledge-v2"})
public class KbFindController {
    private static final String READ="@ss.hasPermi('knowledge:question:list') and @ss.hasPermi('knowledge:question:query')";
    private static final String MAINTAIN=" and ((#type == 'KP' and @ss.hasPermi('knowledge:kp:query')"
            +" and @ss.hasPermi('knowledge:kp:edit')) or (#type == 'METHOD' and @ss.hasPermi('knowledge:question:edit')))";
    private final QuestionFinder finder;
    private final FindAliases aliases;

    public KbFindController(QuestionFinder finder,FindAliases aliases) {
        this.finder=finder;
        this.aliases=aliases;
    }

    @PostMapping
    @PreAuthorize(READ)
    public AjaxResult find(@RequestBody Map<String,Object> input) {
        return AjaxResult.success(finder.find(input));
    }

    @PostMapping("/detail")
    @PreAuthorize(READ)
    public AjaxResult detail(@RequestBody Map<String,Object> input) {
        return AjaxResult.success(finder.detail(input));
    }

    @GetMapping("/options")
    @PreAuthorize(READ + MAINTAIN)
    public AjaxResult options(@RequestParam String type,@RequestParam String subject,@RequestParam String word) {
        return AjaxResult.success(aliases.options(type,subject,word));
    }

    @PostMapping("/alias")
    @PreAuthorize(READ + " and ((#input['type'] == 'KP' and @ss.hasPermi('knowledge:kp:query')"
            +" and @ss.hasPermi('knowledge:kp:edit')) or (#input['type'] == 'METHOD' and @ss.hasPermi('knowledge:question:edit')))")
    public AjaxResult register(@RequestBody Map<String,Object> input) {
        return AjaxResult.success(aliases.add(input,SecurityUtils.getUsername()));
    }

    @PostMapping("/alias/{type}/{id}/retire")
    @PreAuthorize(READ + MAINTAIN)
    public AjaxResult retire(@PathVariable String type,@PathVariable String id) {
        return AjaxResult.success(aliases.retire(type,id,SecurityUtils.getUsername()));
    }
}
