package com.ruoyi.web.controller.knowledge;

import com.ruoyi.common.annotation.Log;
import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.enums.BusinessType;
import com.ruoyi.knowledge.productlibrary.ProductLibraryModels;
import com.ruoyi.knowledge.taskcenter.TaskCenterTeachingArchiveRequest;
import com.ruoyi.knowledge.taskcenter.TaskCenterTeachingArchiveService;
import com.ruoyi.web.core.docs.CoreApi;
import jakarta.validation.Valid;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/knowledge/task-center/executions")
@ConditionalOnProperty(prefix = "knowledge.task-center", name = "enabled", havingValue = "true")
public class KbTaskCenterTeachingArchiveController extends BaseController {
    private final TaskCenterTeachingArchiveService archive;

    public KbTaskCenterTeachingArchiveController(TaskCenterTeachingArchiveService archive) {
        this.archive = archive;
    }

    @PostMapping("/{id}/teaching-archive")
    @PreAuthorize("@ss.hasPermi('knowledge:client:execute')")
    @Log(title = "工作台成品配套归档", businessType = BusinessType.INSERT, isSaveRequestData = false)
    @CoreApi(value = "taskCenter.archiveTeachingComposition", response = ProductLibraryModels.VersionView.class, published = false)
    public AjaxResult archive(@PathVariable String id, @Valid @RequestBody TaskCenterTeachingArchiveRequest body) {
        return success(archive.archive(id, body));
    }
}
