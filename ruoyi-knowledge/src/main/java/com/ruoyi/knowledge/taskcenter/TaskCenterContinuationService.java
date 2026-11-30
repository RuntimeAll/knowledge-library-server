package com.ruoyi.knowledge.taskcenter;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.knowledge.taskcenter.mapper.TaskCenterMapper;
import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.array;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.check;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.hash;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.hashText;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.key;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.object;

/** An explicit owner continuation intent. Running input stays immutable; result arrival consumes one queued intent. */
@Service
@ConditionalOnProperty(prefix="knowledge.task-center", name="enabled", havingValue="true")
public class TaskCenterContinuationService {
    private final TaskCenterMapper mapper;
    private final TaskCenterTaskService tasks;
    private final TaskCenterAccess access;
    private final TaskCenterValidation validation;
    private TaskCenterProductReference references;

    @org.springframework.beans.factory.annotation.Autowired
    void productReferences(TaskCenterProductReference service) { references = service; }
    public TaskCenterContinuationService(TaskCenterMapper mapper, TaskCenterTaskService tasks, TaskCenterAccess access, TaskCenterValidation validation) {
        this.mapper = mapper; this.tasks = tasks; this.access = access; this.validation = validation;
    }
    @Transactional
    public TaskCenterModels.Receipt continueTask(String id, TaskCenterModels.Continue request) {
        var work = tasks.locked(id); var original = tasks.repeat(work, "CONTINUE", request.operationKey(), request);
        if (original != null) { return original; } tasks.version(work, request.expectedRowVersion());
        if ("RUNNING".equals(work.lifecycleState) && work.currentExecutionId != null) {
            var current = mapper.execution(work.currentExecutionId);
            check(current == null || !"WAITING_INPUT".equals(current.state), "请先回答本轮补充问题", 409);
        }
        var next = prepare(work, request); String from = work.lifecycleState; String requestHash = hash(JSONObject.of("action", "CONTINUE", "request", TaskCenterTaskService.safe(request)));
        if ("RUNNING".equals(from)) {
            check(mapper.queuedContinuation(id) == null, "已有下一轮待处理意图，请等待本轮回传", 409);
            tasks.advance(work, from, "本轮制作中，下一轮要求已提交");
            var data = TaskCenterTaskService.safe(request); data.put("nextSpec", next.raw());
            return tasks.record(work, "CONTINUATION_QUEUED", "USER", access.ownerId(), request.operationKey(), requestHash, data, tasks.receipt(work, request.operationKey(), "CONTINUATION_QUEUED", null), from);
        }
        var basis = work.currentResultId == null ? null : mapper.result(work.currentResultId);
        var feedback = feedback(work, request.supplement(), basis);
        if (List.of("COMPLETED", "TERMINATED").contains(from)) {
            var child = tasks.create(next, "WEB_FUNCTION", work.ownerUserId, work.ownerUsername,
                    "continue:" + hashText(work.id + ":" + key(request.operationKey())), requestHash, work, feedback, basis, "CONTINUED");
            tasks.advance(work, from, work.stageMessage);
            return tasks.record(work, "CONTINUED", "USER", access.ownerId(), request.operationKey(), requestHash, TaskCenterTaskService.safe(request), tasks.receipt(work, request.operationKey(), "CONTINUED", child.id), from);
        }
        check(List.of("PENDING", "AWAITING_CONFIRMATION").contains(from), "当前状态不能继续制作", 409);
        if ("PENDING".equals(from)) { tasks.closeExecution(work, "SUPERSEDED"); }
        round(work, next, feedback, basis, "continue:" + hashText(work.id + ":" + request.operationKey()), requestHash);
        return tasks.record(work, "CONTINUED", "USER", access.ownerId(), request.operationKey(), requestHash, TaskCenterTaskService.safe(request), tasks.receipt(work, request.operationKey(), "CONTINUED", null), from);
    }
    TaskCenterModels.Spec prepare(TaskCenterRows.Work work, TaskCenterModels.Continue request) {
        String supplement = request.supplement(); var added = request.attachments() == null ? List.<TaskCenterModels.InputAsset>of() : request.attachments();
        check(supplement == null || supplement.length() <= 4000, "补充要求最多4000字", 400);
        check(supplement != null && !supplement.isBlank() || !added.isEmpty() || request.nextSpec() != null,
                "请补充要求、添加参考资料或调整配置", 400);
        var spec = object(mapper.submission(work.currentSubmissionId).configJson); var assets = spec.getList("attachments", TaskCenterModels.InputAsset.class);
        var merged = new ArrayList<JSONObject>(); var seen = new java.util.HashSet<String>();
        for (var item : assets == null ? List.<TaskCenterModels.InputAsset>of() : assets) { seen.add(item.assetId()); merged.add(JSONObject.of("assetId", item.assetId(), "order", merged.size()+1, "selectionNote", item.selectionNote())); }
        for (int i=0; i<added.size(); i++) {
            var item = added.get(i); check(item != null && item.order()==i+1, "新增参考顺序须从1连续", 400);
            check(seen.add(item.assetId()), "参考资料只接收新增项，请勿重复提交已有资料", 400);
            merged.add(JSONObject.of("assetId", item.assetId(), "order", merged.size()+1, "selectionNote", item.selectionNote()));
        }
        spec.put("attachments", merged); String previous = spec.getString("requirements");
        if (supplement != null && !supplement.isBlank()) { spec.put("requirements", (previous == null || previous.isBlank() ? "" : previous + "\n\n") + "补充要求\n" + supplement); }
        if (request.nextSpec() == null) {
            check(spec.get("configSchemaVersion") == null, "新一轮请明确核对完整配置", 409);
            var next = TaskCenterModels.Spec.fromJson(spec);
            validation.spec(next, work.ownerUsername);
            return next;
        }
        var next = request.nextSpec();
        check(work.taskType.equals(next.taskType()) && java.util.Objects.equals(spec.getString("type"), next.type())
                && java.util.Objects.equals(spec.getObject("skillRef", TaskCenterModels.SkillRef.class), next.skillRef()),
                "变更资料类型请新建任务", 400);
        check(java.util.Objects.equals(spec.getString("requirements"), next.requirements())
                && java.util.Objects.equals(spec.getList("attachments", TaskCenterModels.InputAsset.class), next.attachments()),
                "新一轮必须保留此前要求及本次新增参考的顺序", 400);
        var product = next.raw().getObject("referenceProduct", TaskCenterModels.ProductRef.class);
        if (product == null) { return validation.publish(next, work.ownerUsername); }
        var published = validation.publish(next, work.ownerUsername, true);
        var prior = spec.getJSONObject("referenceProductSnapshot");
        var same = prior != null && product.workId().equals(prior.getString("workId")) && product.versionId().equals(prior.getString("versionId"));
        var origin = same ? prior.getObject("originResult", TaskCenterModels.OriginResult.class) : null;
        var snapshot = references.snapshot(product, origin, work.ownerUserId);
        return TaskCenterModels.Spec.fromJson(TaskCenterProductReference.editableSpec(published, snapshot));
    }
    private JSONArray feedback(TaskCenterRows.Work work, String supplement, TaskCenterRows.Result basis) {
        var submission = mapper.submission(work.currentSubmissionId);
        return snapshot(work, submission, supplement, basis);
    }
    /** v2 keeps source hashes/references; complete older envelopes/results stay immutable and readable through rounds. */
    static JSONArray snapshot(TaskCenterRows.Work work, TaskCenterRows.Submission submission, String supplement, TaskCenterRows.Result basis) {
        var explicitFeedback = new JSONArray();
        for (var value : array(submission.feedbackSnapshotJson)) {
            var item=(JSONObject)value; if (!"CONTINUATION".equals(item.getString("kind"))) { explicitFeedback.add(item); }
        }
        var resultRef=basis == null ? null : JSONObject.of("resultId",basis.id,"resultVersion",basis.resultVersion,
                "manifestHash",basis.manifestHash,"executionId",basis.executionId);
        var context = JSONObject.of("sourceTaskId", work.id, "sourceSubmissionId", submission.id, "parentTaskId", work.parentTaskId,
                "inputHash", submission.inputHash, "specSnapshot", object(submission.configJson), "feedbackSnapshot", explicitFeedback,
                "supplement", supplement, "basedOnResult", resultRef);
        var snapshot = JSONObject.of("schemaVersion", "task-continuation/v2", "context", context, "contextHash", hash(context));
        var feedback = new JSONArray(); feedback.add(JSONObject.of("kind", "CONTINUATION", "supplement", supplement, "continuationContext", snapshot)); return feedback;
    }
    void round(TaskCenterRows.Work work, TaskCenterModels.Spec next, JSONArray feedback, TaskCenterRows.Result basis, String key, String hash) {
        work.revision++; var submission = tasks.submission(work, next.raw(), feedback, basis, key, hash);
        var execution = tasks.execution(work, submission, mapper.maxAttempt(work.id)+1);
        mapper.insertSubmission(submission); tasks.insertAssets(submission.id, next); mapper.insertExecution(execution);
        work.currentSubmissionId=submission.id; work.currentExecutionId=execution.id; work.displayTitle=tasks.title(next);
        tasks.advance(work, "PENDING", "下一轮要求已冻结，等待Mac领取");
    }
    void activateQueued(TaskCenterRows.Work work, TaskCenterRows.Result result, TaskCenterRows.Action queued) {
        if (queued == null) { return; } var data = object(queued.requestJson); var next = TaskCenterModels.Spec.fromJson(data.getJSONObject("nextSpec"));
        validation.spec(next, work.ownerUsername);
        var feedback = feedback(work, data.getString("supplement"), result); String from=work.lifecycleState;
        round(work, next, feedback, result, "queued:"+hashText(queued.id), queued.requestHash);
        var detail = JSONObject.of("queuedActionId", queued.id, "sourceResultId", result.id);
        tasks.record(work, "CONTINUATION_ACTIVATED", "SYSTEM", "task-center", "activate:"+queued.id, hash(detail), detail, tasks.receipt(work, "activate:"+queued.id, "CONTINUATION_ACTIVATED", null), from);
    }
    static JSONObject context(TaskCenterRows.Submission submission) {
        for (var value : array(submission.feedbackSnapshotJson)) { var item=(JSONObject)value; if ("CONTINUATION".equals(item.getString("kind"))) { return item.getJSONObject("continuationContext"); } }
        return null;
    }
}
