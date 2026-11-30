package com.ruoyi.knowledge.taskcenter;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.knowledge.mapper.KbLayoutMapper;
import com.ruoyi.knowledge.taskcenter.mapper.TaskCenterMapper;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.*;

@Service
@ConditionalOnProperty(prefix="knowledge.task-center", name="enabled", havingValue="true")
public class TaskCenterWithdrawal {
    private final TaskCenterMapper mapper;
    private final TaskCenterAccess access;
    private final TaskCenterTaskService tasks;
    private final KbLayoutMapper layouts;

    public TaskCenterWithdrawal(TaskCenterMapper mapper, TaskCenterAccess access, TaskCenterTaskService tasks, KbLayoutMapper layouts) {
        this.mapper = mapper;
        this.access = access;
        this.tasks = tasks;
        this.layouts = layouts;
    }

    @Transactional
    public TaskCenterModels.Receipt withdraw(String taskId, TaskCenterModels.Withdraw request) {
        var work = tasks.locked(taskId);
        var repeat = tasks.repeat(work, "WITHDRAWN", request.operationKey(), request);
        if (repeat != null) { return repeat; }
        tasks.version(work, request.expectedRowVersion());
        check("PENDING".equals(work.lifecycleState) && work.currentExecutionId != null, "仅待领取任务可以撤回修改", 409);
        var execution = mapper.lockExecution(work.currentExecutionId);
        check(execution != null && "QUEUED".equals(execution.state) && execution.executorId == null,
                "任务已被领取，请刷新后操作", 409);
        var submission = mapper.submission(work.currentSubmissionId);
        check(submission != null && submission.id.equals(execution.submissionId), "待撤回规格已变化", 409);

        var draft = copyDraft(work, submission, request);
        execution.state = "SUPERSEDED";
        execution.epoch++;
        execution.leaseUntil = 0;
        execution.updatedAt = System.currentTimeMillis();
        mapper.updateExecution(execution);
        work.terminationReason = "WITHDRAWN";
        tasks.advance(work, "TERMINATED", "已撤回，可在草稿中修改后重新发布");
        var receipt = new TaskCenterModels.Receipt(work.id, request.operationKey(), "WITHDRAWN", "APPLIED",
                work.lifecycleState, Long.toString(work.rowVersion), work.currentSubmissionId, work.currentExecutionId,
                work.currentResultId, null, work.parentTaskId, null, null, draft.id, draft.draftRevision,
                Long.toString(draft.rowVersion), "WITHDRAWN");
        return tasks.record(work, "WITHDRAWN", "USER", access.ownerId(), request.operationKey(),
                hash(JSONObject.of("action", "WITHDRAWN", "request", TaskCenterTaskService.safe(request))),
                TaskCenterTaskService.safe(request), receipt, "PENDING");
    }

    private TaskCenterRows.Draft copyDraft(TaskCenterRows.Work work, TaskCenterRows.Submission submission, TaskCenterModels.Withdraw request) {
        var draft = new TaskCenterRows.Draft();
        draft.id = id();
        draft.ownerUserId = work.ownerUserId;
        draft.state = "EDITING";
        draft.rowVersion = 1;
        draft.draftRevision = 1;
        draft.epoch = 1;
        draft.createdAt = draft.updatedAt = System.currentTimeMillis();
        draft.createOperationKey = "withdraw:" + hashText(work.id + ":" + request.operationKey());
        draft.createRequestHash = hash(request);

        var editable = object(submission.configJson);
        String layout = editable.getString("layoutVersionId");
        var exact = editable.getJSONObject("materialTemplateRef");
        String versionId = layout != null ? layout : exact == null ? null : exact.getString("versionId");
        if (!editable.containsKey("materialTemplateSelection")) {
            if (versionId == null) { editable.put("materialTemplateSelection", null); }
            else {
                var version = layouts.version(number(versionId));
                if (version != null) {
                    editable.put("materialTemplateSelection", JSONObject.of("templateId", String.valueOf(version.getExperienceId()), "policy", "LATEST_PUBLISHED"));
                }
            }
        }
        var product = editable.getJSONObject("referenceProductSnapshot");
        for (String key : List.of("layoutVersionId", "materialTemplateRef", "materialTemplateSnapshot", "referenceProductSnapshot", "productionCapabilityRef")) {
            editable.remove(key);
        }
        var context = JSONObject.of("kind", "WITHDRAWN_TASK_CONTEXT", "sourceTaskId", work.id,
                "sourceSubmissionId", submission.id, "inputHash", submission.inputHash, "taskType", work.taskType, "editableSpec", editable);
        context.put("contextHash", hash(context));
        var messages = new JSONArray();
        messages.add(context);
        if (product != null) { messages.add(TaskCenterProductReference.contextRecord("SET", draft.draftRevision, product)); }
        if (editable.getString("requirements") != null) {
            var attachments = editable.getList("attachments", TaskCenterModels.InputAsset.class);
            messages.add(JSONObject.of("kind", "MESSAGE", "messageId", id(), "role", "user", "content", editable.getString("requirements"),
                    "assetRefs", attachments == null ? List.of() : attachments.stream().map(TaskCenterModels.InputAsset::assetId).toList(),
                    "createdAt", draft.createdAt));
        }
        draft.messagesJson = canonical(messages);
        draft.createReceiptJson = canonical(TaskCenterDraftService.view(draft));
        mapper.insertDraft(draft);
        return draft;
    }

    static JSONObject context(TaskCenterRows.Draft draft) {
        if (draft == null) { return null; }
        var entries = array(draft.messagesJson);
        if (entries.isEmpty()) { return null; }
        var first = entries.getJSONObject(0);
        if (first == null || !"WITHDRAWN_TASK_CONTEXT".equals(first.getString("kind"))) { return null; }
        var content = new JSONObject(first);
        var expected = content.remove("contextHash");
        check(hash(content).equals(expected), "撤回草稿来源无法核对", 409);
        return first;
    }
}
