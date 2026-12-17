package com.ruoyi.web.controller.knowledge;

import com.ruoyi.common.annotation.Log;
import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.enums.BusinessType;
import com.ruoyi.knowledge.composition.KbCompositionSourceService;
import org.springframework.context.annotation.Profile;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile({"task-center-local", "knowledge-v2"})
@RequestMapping("/knowledge/material")
public class KbCompositionSourceController extends BaseController {
    private final KbCompositionSourceService sources;

    public KbCompositionSourceController(KbCompositionSourceService sources) {
        this.sources = sources;
    }

    @PutMapping("/{id}/exam-source")
    @PreAuthorize("@ss.hasPermi('knowledge:material:edit') and @ss.hasPermi('knowledge:source:query')")
    @Log(title = "结构卷原卷来源", businessType = BusinessType.UPDATE)
    public AjaxResult bindSource(@PathVariable long id, @RequestBody KbCompositionSourceService.Command command) {
        return success(sources.bind(id, command));
    }
}
