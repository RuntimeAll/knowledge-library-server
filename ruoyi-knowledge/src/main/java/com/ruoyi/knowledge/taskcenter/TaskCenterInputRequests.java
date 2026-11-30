package com.ruoyi.knowledge.taskcenter;

import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.knowledge.taskcenter.TaskCenterModels.*;
import com.ruoyi.knowledge.taskcenter.mapper.TaskCenterMapper;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.*;

@Service
@ConditionalOnProperty(prefix="knowledge.task-center", name="enabled", havingValue="true")
public class TaskCenterInputRequests {
    private final TaskCenterMapper mapper;
    private final TaskCenterTaskService tasks;
    private final TaskCenterContinuationService continuations;
    private final TaskCenterAccess access;

    public TaskCenterInputRequests(TaskCenterMapper mapper, TaskCenterTaskService tasks,
            TaskCenterContinuationService continuations, TaskCenterAccess access) {
        this.mapper = mapper;
        this.tasks = tasks;
        this.continuations = continuations;
        this.access = access;
    }

    @Transactional
    public Receipt answer(String id, InputAnswer request) {
        var work = tasks.locked(id);
        var repeat = tasks.repeat(work, "INPUT_PROVIDED", request.operationKey(), request);
        if (repeat != null) { return repeat; }
        tasks.version(work, request.expectedRowVersion());
        check("RUNNING".equals(work.lifecycleState) && Objects.equals(work.currentExecutionId, request.sourceExecutionId()),
                "补充请求不属于当前执行", 409);
        var execution = mapper.lockExecution(work.currentExecutionId);
        check(execution != null && "WAITING_INPUT".equals(execution.state), "补充请求已处理或不再有效", 409);
        var pending = pending(mapper, work, execution);
        check(pending != null && pending.requestId().equals(request.requestId())
                && pending.requestHash().equals(request.requestHash()), "补充问题已变化，请刷新", 409);
        var submission = mapper.submission(work.currentSubmissionId);
        var original = object(submission.configJson).getList("attachments", InputAsset.class);
        var combined = combine(pending, request, original);
        var next = continuations.prepare(work, new Continue(request.operationKey(), request.expectedRowVersion(),
                combined.supplement(), combined.attachments(), request.nextSpec()));
        var basis = work.currentResultId == null ? null : mapper.result(work.currentResultId);
        var feedback = TaskCenterContinuationService.snapshot(work, submission, combined.supplement(), basis);
        feedback.add(JSONObject.of("kind", "INPUT_PROVIDED", "requestId", request.requestId(), "sourceExecutionId", execution.id,
                "requestHash", request.requestHash(), "answers", request.answers(), "resumeCheckpointHash", pending.resumeCheckpointHash(),
                "queuedIntentDecision", request.queuedIntentDecision()));
        execution.state = "SUPERSEDED";
        execution.epoch++;
        execution.leaseUntil = 0;
        execution.updatedAt = System.currentTimeMillis();
        mapper.updateExecution(execution);
        String intent = hash(JSONObject.of("action", "INPUT_PROVIDED", "request", TaskCenterTaskService.safe(request)));
        continuations.round(work, next, feedback, basis, "answer:" + hashText(work.id + ":" + request.operationKey()), intent);
        var detail = TaskCenterTaskService.safe(request);
        detail.put("queuedDisposition", request.queuedIntentDecision() == null ? null : request.queuedIntentDecision().mode());
        detail.put("sealedExecutionId", execution.id);
        return tasks.record(work, "INPUT_PROVIDED", "USER", access.ownerId(), request.operationKey(), intent, detail,
                tasks.receipt(work, request.operationKey(), "INPUT_PROVIDED", null), "RUNNING");
    }

    static NeedsInput pending(TaskCenterMapper mapper, TaskCenterRows.Work work, TaskCenterRows.Execution execution) {
        if (execution == null || !"WAITING_INPUT".equals(execution.state) || !"RUNNING".equals(work.lifecycleState)
                || !execution.id.equals(work.currentExecutionId)) { return null; }
        var action = mapper.currentInputRequest(work.id, execution.id);
        if (action == null) { return null; }
        var request = object(action.requestJson);
        return new NeedsInput(request.getString("requestId"), execution.id, action.requestHash,
                request.getList("questions", InputQuestion.class), request.getList("contextRefs", String.class),
                request.getString("resumeCheckpointHash"), TaskCenterTaskService.queued(mapper.waitingContinuation(work.id), work.revision));
    }

    private record Combined(String supplement, List<InputAsset> attachments) { }

    private Combined combine(NeedsInput pending, InputAnswer request, List<InputAsset> original) {
        var queue = pending.queuedContinuation();
        var decision = request.queuedIntentDecision();
        check(queue == null ? decision == null : decision != null && queue.actionId().equals(decision.queuedActionId())
                && queue.requestHash().equals(decision.requestHash()) && List.of("MERGE", "KEEP_INACTIVE").contains(Objects.toString(decision.mode(), "")),
                "请明确处置当前待排队要求", 409);
        check(request.answers() != null && request.answers().size() == pending.questions().size(), "请逐项回答本轮问题", 400);
        var answers = new java.util.HashMap<String, String>();
        for (var item : request.answers()) {
            check(item != null && item.questionId() != null && item.answer() != null && !item.answer().isBlank()
                    && item.answer().length() <= 2000 && answers.putIfAbsent(item.questionId(), item.answer()) == null,
                    "补充回答无效或重复", 400);
        }
        var sections = new ArrayList<String>();
        boolean merge = decision != null && "MERGE".equals(decision.mode());
        if (merge && queue.supplement() != null && !queue.supplement().isBlank()) { sections.add(queue.supplement()); }
        for (var question : pending.questions()) {
            var answer = answers.get(question.id());
            check(answer != null && (question.options() == null || question.options().isEmpty() || question.options().contains(answer)),
                    "补充回答没有匹配当前问题选项", 400);
            sections.add(question.prompt() + "\n" + answer);
        }
        if (request.supplement() != null && !request.supplement().isBlank()) { sections.add(request.supplement()); }
        var selected = request.attachments() == null ? List.<InputAsset>of() : request.attachments();
        check(selected.isEmpty() || pending.questions().stream().anyMatch(InputQuestion::allowAttachments), "本轮补充不允许上传附件", 400);
        var attachments = new ArrayList<InputAsset>();
        var seen = new HashSet<String>();
        if (original != null) { original.forEach(a -> seen.add(a.assetId())); }
        if (merge) { append(attachments, seen, queue.attachments()); }
        append(attachments, seen, selected);
        return new Combined(String.join("\n\n", sections), attachments);
    }

    private void append(List<InputAsset> merged, HashSet<String> seen, List<InputAsset> files) {
        if (files == null) { return; }
        for (int i = 0; i < files.size(); i++) {
            var file = files.get(i);
            check(file != null && file.order() == i + 1 && file.assetId() != null, "补充附件顺序无效", 400);
            if (seen.add(file.assetId())) {
                merged.add(new InputAsset(file.assetId(), merged.size() + 1, file.selectionNote()));
            }
        }
    }
}
