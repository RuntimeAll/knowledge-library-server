package com.ruoyi.knowledge.taskcenter;

import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.knowledge.taskcenter.mapper.TaskCenterMapper;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.check;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.number;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.object;

/** Read-only original input scope. A worker never receives arbitrary asset-download authority. */
@Service
@ConditionalOnProperty(prefix="knowledge.task-center", name="enabled", havingValue="true")
public class TaskCenterInputService {
    private final TaskCenterMapper mapper;
    private final TaskCenterAccess access;
    public TaskCenterInputService(TaskCenterMapper mapper, TaskCenterAccess access) { this.mapper=mapper; this.access=access; }

    /** The assignment caller has already checked its owner-bound execution. One bounded batch, no per-file queries. */
    List<TaskCenterModels.InputFile> files(TaskCenterRows.Work work, TaskCenterRows.Submission submission) {
        check(work.id.equals(submission.workOrderId) && work.ownerUserId.equals(submission.ownerUserId), "参考提交归属不符", 403);
        var references = references(object(submission.configJson)); if (references.isEmpty()) { return List.of(); }
        var assets = mapper.assets(references.stream().map(item -> number(item.assetId())).toList()).stream()
                .collect(Collectors.toMap(item -> item.assetId, item -> item));
        return references.stream().map(item -> project(work, item, assets.get(number(item.assetId())))).toList();
    }

    @Transactional(readOnly=true)
    public TaskCenterModels.InputFile file(String executionId, String assetId, String executorId) {
        access.worker(executorId); var execution=mapper.execution(executionId); check(execution != null, "执行不存在", 404);
        check(executorId.equals(execution.executorId), "执行不属于该Mac", 403);
        var work=mapper.work(execution.workOrderId);
        check(TaskCenterAccess.permitsWorkerExecution(access, work, execution), "执行归属不符", 403);
        check(execution.id.equals(work.currentExecutionId) && execution.submissionId.equals(work.currentSubmissionId)
                && "RUNNING".equals(execution.state) && "RUNNING".equals(work.lifecycleState), "本执行已被封口", 409);
        check(execution.leaseUntil > System.currentTimeMillis(), "租约过期，请原Mac显式恢复", 410);
        var submission=mapper.submission(execution.submissionId);
        check(submission != null && work.id.equals(submission.workOrderId) && work.ownerUserId.equals(submission.ownerUserId), "参考提交归属不符", 403);
        long requested=number(assetId); check(requested > 0, "参考资产ID无效", 400);
        var reference=references(object(submission.configJson)).stream().filter(item -> number(item.assetId()) == requested).findFirst().orElse(null);
        check(reference != null, "文件不属于当前执行的冻结参考", 403);
        var rows=mapper.assets(List.of(requested)); return project(work, reference, rows.isEmpty() ? null : rows.get(0));
    }

    private List<TaskCenterModels.InputAsset> references(JSONObject spec) {
        var references=spec.getList("attachments", TaskCenterModels.InputAsset.class);
        if (references == null) { return List.of(); }
        check(references.size() <= 100, "冻结参考数量无效", 409); return references;
    }
    private TaskCenterModels.InputFile project(TaskCenterRows.Work work, TaskCenterModels.InputAsset reference, TaskCenterRows.Asset asset) {
        check(asset != null, "参考文件不存在", 404);
        check("READY".equals(asset.status) && Objects.equals(work.ownerUsername, asset.createBy), "参考文件未就绪或不属于提交人", 403);
        return new TaskCenterModels.InputFile(String.valueOf(asset.assetId), reference.order(), asset.originalName, asset.contentType,
                asset.fileSize, asset.sha256, reference.selectionNote());
    }
}
