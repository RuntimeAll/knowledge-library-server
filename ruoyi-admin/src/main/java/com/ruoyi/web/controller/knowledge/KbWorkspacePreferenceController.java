package com.ruoyi.web.controller.knowledge;

import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.knowledge.clientpreference.WorkspacePreferenceModels;
import com.ruoyi.knowledge.clientpreference.WorkspacePreferenceService;
import com.ruoyi.web.core.docs.CoreApi;
import jakarta.validation.Valid;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/knowledge/task-center/workspace-preferences")
@PreAuthorize("@ss.hasPermi('knowledge:client:query')")
@ConditionalOnProperty(prefix="knowledge.task-center", name="enabled", havingValue="true")
public class KbWorkspacePreferenceController extends BaseController {
    private final WorkspacePreferenceService preferences;
    public KbWorkspacePreferenceController(WorkspacePreferenceService preferences) { this.preferences = preferences; }

    @GetMapping
    @CoreApi(value="taskWorkspace.preferenceGet", response=WorkspacePreferenceModels.View.class, published=false)
    public AjaxResult get() { return success(preferences.get()); }

    @PutMapping
    @CoreApi(value="taskWorkspace.preferencePut", response=WorkspacePreferenceModels.View.class, published=false)
    public AjaxResult update(@Valid @RequestBody WorkspacePreferenceModels.Update body) { return success(preferences.update(body)); }
}
