package com.ruoyi.web.controller.knowledge;

import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.knowledge.taskcenter.TaskCenterModels;
import com.ruoyi.knowledge.taskcenter.TaskCenterWorkspaceService;
import com.ruoyi.web.core.docs.CoreApi;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/knowledge/task-center/workspace-threads")
@PreAuthorize("@ss.hasPermi('knowledge:client:query')")
@ConditionalOnProperty(prefix="knowledge.task-center", name="enabled", havingValue="true")
public class KbWorkspaceThreadController extends BaseController {
    private final TaskCenterWorkspaceService workspace;
    public KbWorkspaceThreadController(TaskCenterWorkspaceService workspace) { this.workspace = workspace; }

    @GetMapping
    @CoreApi(value="taskWorkspace.threadList", response=TaskCenterModels.WorkspaceThreadPage.class, published=false)
    public AjaxResult threads(@RequestParam(defaultValue="1") int pageNum, @RequestParam(defaultValue="20") int pageSize,
            @RequestParam(required=false) String keyword, @RequestParam(required=false) String state) {
        return success(workspace.threads(pageNum, pageSize, keyword, state));
    }

    @GetMapping("/{rootTaskId}/rounds")
    @CoreApi(value="taskWorkspace.roundList", response=TaskCenterModels.WorkspaceRoundPage.class, published=false)
    public AjaxResult rounds(@PathVariable String rootTaskId, @RequestParam(defaultValue="1") int pageNum,
            @RequestParam(defaultValue="20") int pageSize) {
        return success(workspace.rounds(rootTaskId, pageNum, pageSize));
    }
}
