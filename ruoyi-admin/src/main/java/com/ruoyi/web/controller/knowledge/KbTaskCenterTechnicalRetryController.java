package com.ruoyi.web.controller.knowledge;

import com.ruoyi.common.annotation.Log;
import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.enums.BusinessType;
import com.ruoyi.knowledge.taskcenter.TaskCenterModels;
import com.ruoyi.knowledge.taskcenter.TaskCenterTechnicalRetryRequest;
import com.ruoyi.knowledge.taskcenter.TaskCenterTechnicalRetryService;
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
public class KbTaskCenterTechnicalRetryController extends BaseController {
    private final TaskCenterTechnicalRetryService retry;

    public KbTaskCenterTechnicalRetryController(TaskCenterTechnicalRetryService retry) {
        this.retry = retry;
    }

    @PostMapping("/{id}/technical-retry")
    @PreAuthorize("@ss.hasPermi('knowledge:client:execute')")
    @Log(title = "本人制作任务精确技术重试", businessType = BusinessType.UPDATE, isSaveRequestData = false)
    @CoreApi(value = "taskCenter.retryTechnicalWait", response = TaskCenterModels.Receipt.class, published = false)
    public AjaxResult retry(@PathVariable String id, @Valid @RequestBody TaskCenterTechnicalRetryRequest command) {
        return success(retry.retry(id, command));
    }
}
