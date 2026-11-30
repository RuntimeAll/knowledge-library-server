package com.ruoyi.knowledge.taskcenter;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.knowledge.taskcenter.mapper.TaskCenterMapper;
import java.util.List;
import java.util.Objects;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.canonical;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.check;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.hash;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.hashText;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.id;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.input;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.key;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.number;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.object;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.read;

/** Owner commands and database-authoritative lifecycle. No teaching decision or renderer is called here. */
@Service
@ConditionalOnProperty(prefix="knowledge.task-center", name="enabled", havingValue="true")
public class TaskCenterTaskService {
    private final TaskCenterMapper mapper;
    private final TaskCenterAccess access;
    private final TaskCenterValidation validation;
    private final org.springframework.transaction.support.TransactionTemplate transactions;
    private TaskCenterProductReference references;

    @org.springframework.beans.factory.annotation.Autowired
    void productReferences(TaskCenterProductReference service) { references = service; }
    public TaskCenterTaskService(TaskCenterMapper mapper, TaskCenterAccess access, TaskCenterValidation validation, org.springframework.transaction.PlatformTransactionManager manager) {
        this.mapper = mapper; this.access = access; this.validation = validation; this.transactions = new org.springframework.transaction.support.TransactionTemplate(manager);
    }
    public TaskCenterModels.Receipt submit(TaskCenterModels.Submit request) {
        try { return transactions.execute(status -> accept(request)); }
        catch (org.springframework.dao.DuplicateKeyException ex) {
            var previous = mapper.submissionKey(access.ownerId(), key(request.operationKey()));
            if (previous == null) { throw ex; }
            check(hash(safe(request)).equals(previous.requestHash), "提交键已绑定其他规格", 409); return submissionReceipt(previous);
        }
    }
    private TaskCenterModels.Receipt accept(TaskCenterModels.Submit request) {
        String ownerId = access.ownerId(); key(request.operationKey());
        check("task-center/v1".equals(request.schemaVersion()), "配置版本不支持", 400);
        var previous = mapper.submissionKey(ownerId, request.operationKey()); String hash = hash(safe(request));
        if (previous != null) { check(hash.equals(previous.requestHash), "提交键已绑定其他规格", 409); return submissionReceipt(previous); }
        check(List.of("WEB_FUNCTION", "WEB_CHAT").contains(request.origin()), "入口类型无效", 400);
        TaskCenterRows.Draft draft = null;
        if ("WEB_CHAT".equals(request.origin())) {
            check(request.draftRef() != null, "缺少草稿依据", 400);
            var ref = request.draftRef(); draft = mapper.lockDraft(ref.draftId()); access.own(draft);
            confirmDraft(draft, request);
            check(!TaskCenterProductReference.selected(TaskCenterProductReference.current(draft)),
                    "请从所选成品版本入口确认发布或先清空参考", 409);
        } else {
            check(request.draftRef() == null && request.draftConfirmation() == null
                    && !request.spec().raw().containsKey("configSchemaVersion"), "请从当前草稿核对并发布新配置", 400);
        }
        var spec = validation.publish(request.spec(), access.username());
        var work = submitDraft(spec, request, ownerId, hash, draft);
        if (draft != null) { closeSubmittedDraft(draft, work.id); }
        return submissionReceipt(mapper.submission(work.currentSubmissionId));
    }
    public TaskCenterModels.Receipt submitProductReference(TaskCenterModels.ProductReferenceSubmit request) {
        try { return transactions.execute(status -> acceptProductReference(request)); }
        catch (org.springframework.dao.DuplicateKeyException ex) {
            var previous = mapper.submissionKey(access.ownerId(), key(request.operationKey()));
            if (previous == null) { throw ex; }
            check(hash(safe(request)).equals(previous.requestHash), "提交键已绑定其他规格", 409);
            return submissionReceipt(previous);
        }
    }

    private TaskCenterModels.Receipt acceptProductReference(TaskCenterModels.ProductReferenceSubmit request) {
        String ownerId = access.ownerId();
        check("task-center/v1".equals(request.schemaVersion()), "配置版本不支持", 400);
        var previous = mapper.submissionKey(ownerId, key(request.operationKey()));
        var requestHash = hash(safe(request));
        if (previous != null) {
            check(requestHash.equals(previous.requestHash), "提交键已绑定其他规格", 409);
            return submissionReceipt(previous);
        }
        var draft = mapper.lockDraft(request.draftRef().draftId());
        access.own(draft);
        confirmDraft(draft, new TaskCenterModels.Submit(request.schemaVersion(), request.operationKey(), "WEB_CHAT",
                request.draftRef(), request.spec(), request.draftConfirmation()));
        var context = TaskCenterProductReference.current(draft);
        check(TaskCenterProductReference.selected(context), "草稿未保留所选成品参考", 409);
        var snapshot = references.snapshot(request.referenceProduct(), request.originResult(), ownerId);
        check(hash(snapshot).equals(hash(context.getJSONObject("snapshot"))), "成品参考或来源已变化，请重新选择", 409);
        check(Objects.equals(request.referenceProduct(), request.spec().raw().getObject("referenceProduct", TaskCenterModels.ProductRef.class)),
                "确认配置未绑定所选成品版本", 400);
        var published = validation.publish(request.spec(), access.username(), true);
        var spec = TaskCenterModels.Spec.fromJson(TaskCenterProductReference.editableSpec(published, snapshot));
        var basis = request.originResult() == null ? null : references.exactOrigin(request.referenceProduct(), request.originResult(), ownerId);
        var parent = basis == null ? null : mapper.work(basis.workOrderId);
        var withdrawn = TaskCenterWithdrawal.context(draft);
        var work = withdrawn != null && spec.taskType().equals(withdrawn.getString("taskType"))
                ? submitDraft(spec, new TaskCenterModels.Submit(request.schemaVersion(), request.operationKey(), "WEB_CHAT",
                        request.draftRef(), spec, request.draftConfirmation()), ownerId, requestHash, draft)
                : create(spec, "WEB_CHAT", ownerId, access.username(), request.operationKey(), requestHash, parent,
                        new JSONArray(), basis, "DERIVED");
        closeSubmittedDraft(draft, work.id);
        return submissionReceipt(mapper.submission(work.currentSubmissionId));
    }

    private TaskCenterRows.Work submitDraft(TaskCenterModels.Spec spec, TaskCenterModels.Submit request,
            String ownerId, String requestHash, TaskCenterRows.Draft draft) {
        var context = TaskCenterWithdrawal.context(draft);
        if (context == null || !spec.taskType().equals(context.getString("taskType"))) {
            return create(spec, request.origin(), ownerId, access.username(), request.operationKey(), requestHash, null);
        }
        var parent = mapper.work(context.getString("sourceTaskId"));
        var previous = mapper.submission(context.getString("sourceSubmissionId"));
        check(parent != null && ownerId.equals(parent.ownerUserId) && "WITHDRAWN".equals(parent.terminationReason)
                && previous != null && parent.id.equals(previous.workOrderId)
                && Objects.equals(previous.inputHash, context.getString("inputHash")), "撤回来源已变化", 409);
        var basis = previous.basedOnResultId == null ? null : mapper.result(previous.basedOnResultId);
        return create(spec, request.origin(), ownerId, access.username(), request.operationKey(), requestHash,
                parent, new JSONArray(), basis, "CONTINUED");
    }

    private void confirmDraft(TaskCenterRows.Draft draft, TaskCenterModels.Submit request) {
        var ref = request.draftRef();
        check(!"CLOSED".equals(draft.state) && draft.submittedTaskId == null && draft.draftRevision == ref.draftRevision()
                && draft.rowVersion == number(ref.expectedRowVersion()), "草稿已提交或已变化", 409);
        var confirmation = request.draftConfirmation();
        if (confirmation == null) {
            check("PROPOSED".equals(draft.state) && Objects.equals(draft.proposalHash, ref.proposalHash()), "草稿建议已变化", 409);
            return;
        }
        check("MANUAL".equals(confirmation.mode()), "草稿确认方式无效", 400);
        check(hash(request.spec().raw()).equals(confirmation.confirmedSpecHash()), "核对过的配置已变化，请重新核对", 409);
    }

    private void closeSubmittedDraft(TaskCenterRows.Draft draft, String taskId) {
        draft.state = "CLOSED";
        draft.submittedTaskId = taskId;
        draft.rowVersion++;
        draft.epoch++;
        draft.leaseUntil = 0;
        draft.leaseTokenHash = null;
        draft.updatedAt = System.currentTimeMillis();
        mapper.updateDraft(draft);
    }

    TaskCenterRows.Work create(TaskCenterModels.Spec spec, String origin, String ownerId, String ownerName,
            String operationKey, String requestHash, TaskCenterRows.Work parent) {
        return create(spec, origin, ownerId, ownerName, operationKey, requestHash, parent, new JSONArray(), null, "REASSIGNED");
    }
    TaskCenterRows.Work create(TaskCenterModels.Spec spec, String origin, String ownerId, String ownerName,
            String operationKey, String requestHash, TaskCenterRows.Work parent, JSONArray feedback, TaskCenterRows.Result basis, String relation) {
        long now = System.currentTimeMillis(); var work = new TaskCenterRows.Work();
        work.id = id(); work.ownerUserId = ownerId; work.ownerUsername = ownerName; work.taskType = spec.taskType();
        work.displayTitle = title(spec); work.state = "QUEUED"; work.protocolVersion = "task-center/v1";
        work.lifecycleState = "PENDING"; work.origin = origin; work.revision = 1; work.rowVersion = 1;
        work.lastActionSequence = 1; work.createdAt = now; work.updatedAt = now; work.stageMessage = "等待Mac领取";
        work.skillId = spec.skillRef() == null ? null : spec.skillRef().skillId();
        work.skillVersion = spec.skillRef() == null ? null : spec.skillRef().skillVersion();
        if (parent != null) { work.parentTaskId = parent.id; work.relationType = relation; work.baseResultId = "DERIVED".equals(relation) ? (basis == null ? null : basis.id) : parent.currentResultId; }
        var submission = submission(work, spec.raw(), feedback, basis, operationKey, requestHash);
        var execution = execution(work, submission, 1); work.currentSubmissionId = submission.id; work.currentExecutionId = execution.id;
        mapper.insertWork(work); mapper.insertSubmission(submission); insertAssets(submission.id, spec); mapper.insertExecution(execution);
        record(work, "SUBMITTED", "USER", ownerId, operationKey, requestHash, JSONObject.of("spec", spec.raw()), receipt(work, operationKey, "SUBMITTED", null), null);
        return work;
    }
    public TaskCenterModels.Receipt submissionOperation(String operationKey) {
        var row = mapper.submissionKey(access.ownerId(), key(operationKey)); check(row != null, "提交记录不存在", 404); return submissionReceipt(row);
    }
    private TaskCenterModels.Receipt submissionReceipt(TaskCenterRows.Submission row) {
        var action = mapper.action(row.workOrderId, "USER", row.ownerUserId, row.operationKey);
        check(action != null, "提交回执不存在", 404); return withRequestHash(read(action.responseJson, TaskCenterModels.Receipt.class), action.requestHash == null ? row.requestHash : action.requestHash);
    }
    public TaskCenterModels.TaskPage list(int page, int size, String state, String skill, String origin, String keyword) {
        page(page, size); var query = new TaskCenterRows.Query(access.ownerId(), state, skill, origin, keyword, (long)(page - 1) * size, size);
        long total = mapper.countWorks(query);
        var works = mapper.works(query);
        var queued = works.isEmpty() ? java.util.Map.<String, TaskCenterRows.Action>of()
                : mapper.queuedContinuations(works.stream().map(w -> w.id).toList()).stream()
                        .collect(java.util.stream.Collectors.toMap(a -> a.workOrderId, a -> a));
        var rows = works.stream().map(w -> view(w, false, queued.get(w.id))).toList();
        return new TaskCenterModels.TaskPage(rows, total, page, size);
    }
    public TaskCenterModels.TaskView get(String taskId) { var work = mapper.work(taskId); access.own(work); return view(work, true, mapper.queuedContinuation(taskId)); }
    private TaskCenterModels.TaskView view(TaskCenterRows.Work work, boolean detail, TaskCenterRows.Action continuation) {
        JSONObject spec = null; TaskCenterModels.ResultView current = null;
        TaskCenterModels.NeedsInput needsInput = null; Integer attempt = work.currentAttempt; String type = work.skillId == null ? "adhoc" : "skill";
        if (detail) {
            var submission = mapper.submission(work.currentSubmissionId); spec = object(submission.configJson); type = spec.getString("type");
            if (work.currentResultId != null) { current = resultView(mapper.result(work.currentResultId)); }
            if (work.currentExecutionId != null) {
                var execution = mapper.execution(work.currentExecutionId);
                if (execution != null) {
                    attempt = execution.attemptNo;
                    needsInput = TaskCenterInputRequests.pending(mapper, work, execution);
                }
            }
        }
        var ref = work.skillId == null ? null : new TaskCenterModels.SkillRef(work.skillId, work.skillVersion);
        return new TaskCenterModels.TaskView(work.id, work.displayTitle, work.origin, type, work.taskType, ref,
                work.lifecycleState, String.valueOf(work.rowVersion), work.revision, attempt, work.currentSubmissionId,
                work.currentExecutionId, work.currentResultId, spec, work.stageMessage, current, work.createdAt, work.updatedAt,
                work.parentTaskId, work.relationType, queued(continuation, work.revision),
                "AWAITING_CONFIRMATION".equals(work.lifecycleState) && work.currentResultId != null
                        && (!detail || current != null && Objects.equals(work.currentExecutionId, current.executionId())), needsInput);
    }
    static TaskCenterModels.QueuedContinuation queued(TaskCenterRows.Action action, int revision) {
        if (action == null) { return null; } var request = object(action.requestJson);
        return new TaskCenterModels.QueuedContinuation(action.id, action.submissionId, request.getString("supplement"),
                request.getList("attachments", TaskCenterModels.InputAsset.class), revision + 1, action.createdAt, action.requestHash);
    }
    public TaskCenterModels.ResultPage results(String id, int page, int size) {
        access.own(mapper.work(id)); page(page, size); long total = mapper.countResults(id);
        return new TaskCenterModels.ResultPage(mapper.results(id, (long)(page - 1) * size, size).stream().map(this::resultView).toList(), total, page, size);
    }
    public TaskCenterModels.ResultView result(String taskId, String resultId) {
        access.own(mapper.work(taskId)); var result = mapper.result(resultId);
        check(result != null && taskId.equals(result.workOrderId), "结果不存在", 404); return resultView(result);
    }
    TaskCenterModels.ResultView resultView(TaskCenterRows.Result result) {
        return new TaskCenterModels.ResultView(result.id, result.resultVersion, result.manifestHash, object(result.manifestJson), result.executionId, result.createdAt);
    }
    public TaskCenterRows.FileRow file(String taskId, String fileId) {
        access.own(mapper.work(taskId)); var file = mapper.file(taskId, fileId); check(file != null, "文件不存在", 404); return file;
    }
    public TaskCenterModels.Receipt operation(String taskId, String key) {
        access.own(mapper.work(taskId)); var row = mapper.action(taskId, "USER", access.ownerId(), TaskCenterJson.key(key));
        check(row != null, "操作记录不存在", 404); return withRequestHash(read(row.responseJson, TaskCenterModels.Receipt.class), row.requestHash);
    }
    @Transactional
    public TaskCenterModels.Receipt confirm(String taskId, TaskCenterModels.Confirm command) {
        var work = locked(taskId); var old = repeat(work, "CONFIRMED", command.operationKey(), command);
        if (old != null) { return old; }
        version(work, command.expectedRowVersion()); current(work, command.resultId(), command.resultVersion(), command.manifestHash());
        String from = work.lifecycleState; advance(work, "COMPLETED", "用户已确认当前成品");
        return commandRecord(work, "CONFIRMED", command.operationKey(), command, from, null);
    }
    @Transactional
    public TaskCenterModels.Receipt feedback(String taskId, TaskCenterModels.Feedback command) {
        var work = locked(taskId); var old = repeat(work, "FEEDBACK", command.operationKey(), command);
        if (old != null) { return old; } version(work, command.expectedRowVersion());
        check(List.of("RUNNING", "AWAITING_CONFIRMATION").contains(work.lifecycleState), "当前状态不接受过程意见", 409);
        check(command.text() != null && !command.text().isBlank() && command.text().length() <= 4000, "请填写修改意见", 400);
        if (command.targetResultId() != null) { check(work.currentResultId != null && work.currentResultId.equals(command.targetResultId()), "意见所指结果不是当前结果", 409); }
        String from = work.lifecycleState; advance(work, from, work.stageMessage);
        var detail = safe(command); detail.put("application", "NOT_APPLIED"); detail.put("submissionId", work.currentSubmissionId); detail.put("executionId", work.currentExecutionId);
        return commandRecord(work, "FEEDBACK", command.operationKey(), command, from, detail);
    }
    @Transactional
    public TaskCenterModels.Receipt rework(String taskId, TaskCenterModels.Rework command) {
        var work = locked(taskId); var old = repeat(work, "REWORKED", command.operationKey(), command);
        if (old != null) { return old; } version(work, command.expectedRowVersion());
        current(work, command.basedOnResultId(), command.resultVersion(), command.manifestHash());
        check(work.taskType.equals(command.nextSpec().taskType()), "更换资料处理类型请派生新任务", 400);
        var nextSpec = validation.publish(command.nextSpec(), work.ownerUsername).raw(); var feedback = new JSONArray();
        for (String feedbackId : command.feedbackIds() == null ? List.<String>of() : command.feedbackIds()) {
            var item = mapper.actionById(feedbackId);
            check(item != null && work.id.equals(item.workOrderId) && "FEEDBACK".equals(item.actionType), "意见引用无效", 400);
            feedback.add(JSONObject.of("feedbackId", item.id, "actorId", item.actorId, "text", object(item.requestJson).getString("text"), "createdAt", item.createdAt));
        }
        if (command.feedbackText() != null && !command.feedbackText().isBlank()) { feedback.add(JSONObject.of("feedbackId", null, "actorId", access.ownerId(), "text", command.feedbackText(), "createdAt", System.currentTimeMillis())); }
        var previous = mapper.result(work.currentResultId); String from = work.lifecycleState; work.revision++;
        String internalKey = "rework:" + hashText(work.id + ":" + command.operationKey());
        var submission = submission(work, nextSpec, feedback, previous, internalKey, hash(safe(command)));
        var execution = execution(work, submission, mapper.maxAttempt(work.id) + 1);
        mapper.insertSubmission(submission); insertAssets(submission.id, command.nextSpec()); mapper.insertExecution(execution);
        work.currentSubmissionId = submission.id; work.currentExecutionId = execution.id; work.displayTitle = title(command.nextSpec());
        advance(work, "RUNNING", "修改要求已冻结，等待Mac领取新代次");
        return commandRecord(work, "REWORKED", command.operationKey(), command, from, null);
    }
    @Transactional
    public TaskCenterModels.Receipt terminate(String taskId, TaskCenterModels.Terminate command) {
        var work = locked(taskId); var old = repeat(work, "TERMINATED", command.operationKey(), command);
        if (old != null) { return old; } version(work, command.expectedRowVersion());
        check(!"TERMINATED".equals(work.lifecycleState), "任务已经终止", 409);
        String from = work.lifecycleState; closeExecution(work, "CANCELLED"); work.terminationReason = "MANUAL_TERMINATE";
        advance(work, "TERMINATED", command.reason()); return commandRecord(work, "TERMINATED", command.operationKey(), command, from, null);
    }
    @Transactional
    public TaskCenterModels.Receipt reassign(String taskId, TaskCenterModels.Reassign command) {
        var parent = locked(taskId); var old = repeat(parent, "REASSIGNED", command.operationKey(), command);
        if (old != null) { return old; } version(parent, command.expectedRowVersion()); check("TERMINATED".equals(parent.lifecycleState), "只能重派已终止任务", 409);
        var next = validation.publish(command.spec(), parent.ownerUsername);
        var child = create(next, "WEB_FUNCTION", parent.ownerUserId, parent.ownerUsername,
                "child:" + hashText(parent.id + ":" + command.operationKey()), hash(safe(command)), parent);
        String from = parent.lifecycleState; advance(parent, from, parent.stageMessage);
        var result = receipt(parent, command.operationKey(), "REASSIGNED", child.id);
        return record(parent, "REASSIGNED", "USER", access.ownerId(), command.operationKey(), intentHash("REASSIGNED", command), safe(command), result, from);
    }
    public TaskCenterModels.ActionPage events(String taskId, int page, int size) {
        access.own(mapper.work(taskId)); page(page, size); long total = mapper.countActions(taskId);
        var rows = mapper.actions(taskId, (long)(page - 1) * size, size).stream().map(a -> new TaskCenterModels.ActionView(a.id, String.valueOf(a.sequence), a.actionType,
                a.actorKind, a.actorId, a.toState, String.valueOf(a.taskVersion), a.submissionId, a.executionId, a.resultSetId, object(a.requestJson), a.createdAt)).toList();
        return new TaskCenterModels.ActionPage(rows, total, page, size);
    }
    TaskCenterRows.Work locked(String id) { var work = mapper.lockWork(id); access.own(work); check("task-center/v1".equals(work.protocolVersion), "任务不是新协议", 409); return work; }
    TaskCenterModels.Receipt repeat(TaskCenterRows.Work work, String action, String key, Object command) {
        TaskCenterJson.key(key); var row = mapper.action(work.id, "USER", access.ownerId(), key);
        if (row == null) { return null; } check(intentHash(action, command).equals(row.requestHash), "操作键已用于不同意图", 409);
        return withRequestHash(read(row.responseJson, TaskCenterModels.Receipt.class), row.requestHash);
    }
    void version(TaskCenterRows.Work work, String version) { check(work.rowVersion == number(version), "任务版本已变化，请刷新", 409); }
    private void current(TaskCenterRows.Work work, String id, int version, String hash) {
        check("AWAITING_CONFIRMATION".equals(work.lifecycleState) && Objects.equals(work.currentResultId, id), "当前结果已变化", 409);
        var result = mapper.result(id); check(result != null && result.resultVersion == version && Objects.equals(result.manifestHash, hash)
                && Objects.equals(result.executionId, work.currentExecutionId), "结果版本或执行依据已变化", 409);
    }
    void advance(TaskCenterRows.Work work, String state, String message) {
        work.lifecycleState = state; work.state = switch (state) { case "PENDING" -> "QUEUED"; case "AWAITING_CONFIRMATION" -> "RESULT_READY";
            case "TERMINATED" -> "FAILED".equals(work.terminationReason) ? "FAILED" : "CANCELLED"; default -> state; };
        work.stageMessage = message == null ? "" : message; work.rowVersion++; work.lastActionSequence++; work.updatedAt = System.currentTimeMillis();
        check(mapper.updateWork(work) == 1, "任务版本冲突", 409);
    }
    void closeExecution(TaskCenterRows.Work work, String state) {
        if (work.currentExecutionId == null) { return; } var execution = mapper.execution(work.currentExecutionId);
        if (execution != null && !List.of("RETURNED", "FAILED", "CANCELLED").contains(execution.state)) {
            execution.state = state; execution.epoch++; execution.leaseUntil = 0; execution.updatedAt = System.currentTimeMillis(); mapper.updateExecution(execution);
        }
    }
    TaskCenterModels.Receipt receipt(TaskCenterRows.Work work, String key, String action, String child) {
        return new TaskCenterModels.Receipt(work.id, key, action, "APPLIED", work.lifecycleState, String.valueOf(work.rowVersion), work.currentSubmissionId,
                work.currentExecutionId, work.currentResultId, child, work.parentTaskId, null, null);
    }
    private TaskCenterModels.Receipt commandRecord(TaskCenterRows.Work work, String action, String key, Object request, String from, JSONObject detail) {
        var receipt = receipt(work, key, action, null); return record(work, action, "USER", access.ownerId(), key, intentHash(action, request), detail == null ? safe(request) : detail, receipt, from);
    }
    TaskCenterModels.Receipt record(TaskCenterRows.Work work, String action, String actorKind, String actorId, String key,
            String hash, JSONObject request, TaskCenterModels.Receipt receipt, String from) {
        var row = new TaskCenterRows.Action(); row.id = id(); row.workOrderId = work.id; row.sequence = work.lastActionSequence;
        row.actionType = action; row.actorKind = actorKind; row.actorId = actorId; row.operationKey = key; row.requestHash = hash;
        if ("FEEDBACK".equals(action)) {
            receipt = new TaskCenterModels.Receipt(receipt.taskId(), receipt.operationKey(), receipt.action(), receipt.decision(), receipt.state(),
                    receipt.rowVersion(), receipt.submissionId(), receipt.executionId(), receipt.resultId(), receipt.newTaskId(), receipt.parentTaskId(), row.id, null);
        }
        receipt = withRequestHash(receipt, row.requestHash);
        row.requestJson = canonical(request); row.responseJson = canonical(receipt); row.taskVersion = work.rowVersion;
        row.fromState = from; row.toState = work.lifecycleState; row.submissionId = work.currentSubmissionId; row.executionId = work.currentExecutionId;
        row.resultSetId = work.currentResultId; row.createdAt = System.currentTimeMillis(); mapper.insertAction(row); return receipt;
    }
    /** The immutable action/submission hash is authoritative, including receipts saved before this field existed. */
    private TaskCenterModels.Receipt withRequestHash(TaskCenterModels.Receipt receipt, String requestHash) {
        return new TaskCenterModels.Receipt(receipt.taskId(), receipt.operationKey(), receipt.action(), receipt.decision(), receipt.state(),
                receipt.rowVersion(), receipt.submissionId(), receipt.executionId(), receipt.resultId(), receipt.newTaskId(), receipt.parentTaskId(), receipt.feedbackId(), requestHash,
                receipt.draftId(), receipt.draftRevision(), receipt.draftRowVersion(), receipt.reasonCode());
    }
    TaskCenterRows.Submission submission(TaskCenterRows.Work work, JSONObject spec, JSONArray feedback,
            TaskCenterRows.Result basis, String key, String requestHash) {
        var s = new TaskCenterRows.Submission(); s.id = id(); s.workOrderId = work.id; s.ownerUserId = work.ownerUserId; s.revision = work.revision;
        s.operationKey = key; s.requestHash = requestHash; s.configJson = canonical(spec); s.feedbackSnapshotJson = canonical(feedback);
        s.inputHash = hash(input(spec, feedback, basis)); s.basedOnResultId = basis == null ? null : basis.id;
        s.templateSnapshotJson = "{}"; s.layoutVersionId = spec.getString("layoutVersionId") == null ? null : number(spec.getString("layoutVersionId")); s.createdAt = System.currentTimeMillis(); return s;
    }
    TaskCenterRows.Execution execution(TaskCenterRows.Work work, TaskCenterRows.Submission s, int attempt) {
        var e = new TaskCenterRows.Execution(); e.id = id(); e.workOrderId = work.id; e.submissionId = s.id;
        e.state = "QUEUED"; e.attemptNo = attempt; e.inputHash = s.inputHash; e.epoch = 1; e.createdAt = System.currentTimeMillis(); e.updatedAt = e.createdAt; return e;
    }
    void insertAssets(String submission, TaskCenterModels.Spec spec) {
        for (var file : spec.attachments() == null ? List.<TaskCenterModels.InputAsset>of() : spec.attachments()) { mapper.insertInput(submission, number(file.assetId()), file.order()); }
    }
    static JSONObject safe(Object request) {
        var json = object(canonical(request));
        if (request instanceof TaskCenterModels.Submit body) {
            json.put("spec", body.spec().raw());
            if (body.draftConfirmation() == null) { json.remove("draftConfirmation"); }
        }
        if (request instanceof TaskCenterModels.DraftCreate body) {
            if (body.referenceProduct() == null) { json.remove("referenceProduct"); }
            if (body.originResult() == null) { json.remove("originResult"); }
        }
        if (request instanceof TaskCenterModels.DraftMessage body) {
            if (body.expectedRowVersion() == null) { json.remove("expectedRowVersion"); }
            if (body.referenceProductUpdate() == null) { json.remove("referenceProductUpdate"); }
        }
        if (request instanceof TaskCenterModels.ProductReferenceSubmit body) { json.put("spec", body.spec().raw()); }
        if (request instanceof TaskCenterModels.Continue body) {
            if (body.nextSpec() == null) { json.remove("nextSpec"); }
            else { json.put("nextSpec", body.nextSpec().raw()); }
        }
        if (request instanceof TaskCenterModels.InputAnswer body) { json.put("nextSpec", body.nextSpec().raw()); }
        if (request instanceof TaskCenterModels.Rework body) { json.put("nextSpec", body.nextSpec().raw()); }
        if (request instanceof TaskCenterModels.Reassign body) { json.put("spec", body.spec().raw()); }
        if (request instanceof TaskCenterModels.ResultRequest body) { json.put("manifest", body.manifest().raw()); }
        var lease = json.getJSONObject("lease"); if (lease != null) { lease.remove("leaseToken"); } return json;
    }
    private static String intentHash(String action, Object request) { return hash(JSONObject.of("action", action, "request", safe(request))); }
    String title(TaskCenterModels.Spec spec) { return spec.title() == null || spec.title().isBlank() ? ("ADHOC".equals(spec.taskType()) ? "临时任务" : spec.taskType()) + "资料制作" : spec.title(); }
    static void page(int page, int size) { check(page >= 1 && size >= 1 && size <= 100, "分页范围无效", 400); }
}
