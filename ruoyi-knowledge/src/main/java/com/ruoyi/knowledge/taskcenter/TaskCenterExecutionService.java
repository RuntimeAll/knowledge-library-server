package com.ruoyi.knowledge.taskcenter;

import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.knowledge.storage.IKbAssetService;
import com.ruoyi.knowledge.taskcenter.mapper.TaskCenterMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.array;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.canonical;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.check;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.hash;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.hashText;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.id;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.key;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.number;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.object;

/** One outbound Mac assignment, guarded SQL leases, immutable result storage. */
@Service
@ConditionalOnProperty(prefix="knowledge.task-center", name="enabled", havingValue="true")
public class TaskCenterExecutionService {
    private final TaskCenterMapper mapper;
    private final TaskCenterAccess access;
    private final TaskCenterTaskService tasks;
    private final TaskCenterValidation validation;
    private final TaskCenterContinuationService continuations;
    private final TaskCenterInputService inputs;
    private final IKbAssetService assets;
    private final String leaseSecret;
    private final String testRunId;
    private final long leaseMillis;
    private final ReentrantLock dispatchLock = new ReentrantLock();
    public TaskCenterExecutionService(TaskCenterMapper mapper, TaskCenterAccess access, TaskCenterTaskService tasks,
            TaskCenterValidation validation, IKbAssetService assets, TaskCenterContinuationService continuations, TaskCenterInputService inputs,
            @Value("${knowledge.task-center.lease-secret:${token.secret}}") String secret,
            @Value("${knowledge.task-center.lease-seconds:120}") long seconds,
            @Value("${knowledge.task-center.test-run-id:}") String testRunId) {
        this.mapper = mapper; this.access = access; this.tasks = tasks;
        this.validation = validation; this.assets = assets; this.continuations = continuations; this.inputs=inputs; this.leaseSecret = secret; this.testRunId = testRunId;
        check(secret != null && secret.length() >= 16 && seconds >= 10 && seconds <= 600, "租约配置无效", 400); this.leaseMillis = seconds * 1000;
    }
    @Transactional
    public TaskCenterModels.Assignment claim(TaskCenterModels.Claim request) {
        access.worker(request.executorId());
        check(request.acceptedKinds() != null && !request.acceptedKinds().isEmpty()
                && request.acceptedKinds().stream().allMatch(List.of("TASK_EXECUTION", "DRAFT_TRIAGE")::contains), "领取能力无效", 400);
        check(request.capabilities() != null && !request.capabilities().isEmpty() && request.capabilities().size() <= 50, "缺少实际handler能力快照", 400);
        for (var capability : request.capabilities()) { check(capability.skillId() != null && capability.skillVersion() != null && capability.taskTypes() != null && !capability.taskTypes().isEmpty(), "handler能力无效", 400); }
        var production = request.productionCapabilities() == null ? List.<TaskCenterModels.ProductionCapability>of() : request.productionCapabilities();
        check(production.size() <= 50 && production.stream().allMatch(TaskCenterProductionRegistry::valid), "制作能力指纹无效", 400);
        boolean references = "frozen-reference/v1".equals(request.referenceResourceProtocolVersion());
        check(request.referenceResourceProtocolVersion() == null || references, "冻结参考资源协议无效", 400);
        String exact = request.exactTaskId();
        String exactSubmission = request.exactSubmissionId();
        check((exact == null) == (exactSubmission == null), "准确领取须同时指定任务和提交", 400);
        String acceptanceRun = exact == null ? null : exactClaimRun(request, production, exact, exactSubmission);
        String claimOwner = acceptanceRun == null ? access.workerOwner() : TaskCenterOnlineAcceptance.OWNER;
        dispatchLock.lock(); boolean deferred = TransactionSynchronizationManager.isSynchronizationActive();
        if (deferred) { TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCompletion(int status) { dispatchLock.unlock(); }
        }); }
        try {
            check(mapper.inFlightExecution(request.executorId()) == null && mapper.inFlightDraft(request.executorId()) == null,
                    "已有在途工作，请用原assignment显式对账或恢复", 409);
            var pending = request.acceptedKinds().contains("TASK_EXECUTION") ? mapper.pendingExecutions(claimOwner, request.capabilities(), production, references, exact, exactSubmission) : List.<TaskCenterRows.Execution>of();
            var draftRows = request.acceptedKinds().contains("DRAFT_TRIAGE") ? mapper.pendingDrafts(access.workerOwner()) : List.<TaskCenterRows.Draft>of();
            if (!draftRows.isEmpty() && (pending.isEmpty() || draftRows.get(0).createdAt <= pending.get(0).createdAt)) {
                var draft = mapper.lockDraft(draftRows.get(0).id);
                check("PENDING_TRIAGE".equals(draft.state), "草稿状态已变化", 409);
                draft.state = "TRIAGING"; draft.executorId = request.executorId(); draft.leaseUntil = System.currentTimeMillis() + leaseMillis;
                draft.leaseTokenHash = hashText(token("DRAFT_TRIAGE", draft.id, draft.epoch, draft.executorId)); draft.updatedAt = System.currentTimeMillis();
                mapper.updateDraft(draft); return draftAssignment(draft, token("DRAFT_TRIAGE", draft.id, draft.epoch, draft.executorId));
            }
            if (pending.isEmpty()) { return null; }
            var execution = pending.get(0); var work = mapper.lockWork(execution.workOrderId); execution = mapper.lockExecution(execution.id);
            check(work != null && execution != null && execution.id.equals(work.currentExecutionId)
                    && execution.submissionId.equals(work.currentSubmissionId)
                    && "QUEUED".equals(execution.state), "执行或当前提交已变化", 409);
            if (exact != null) {
                check(exact.equals(work.id) && exactSubmission.equals(work.currentSubmissionId)
                        && exactSubmission.equals(execution.submissionId), "待领取的准确任务或提交已变化", 409);
            }
            if (acceptanceRun != null) {
                check(access.ownsOnlineAcceptance(work) && acceptanceRun.equals(access.onlineAcceptanceRun(work.id, execution.submissionId)),
                        "线上验收任务归属或登记已变化", 403);
            }
            execution.state = "RUNNING"; execution.executorId = request.executorId(); execution.leaseUntil = System.currentTimeMillis() + leaseMillis;
            String lease = token("TASK_EXECUTION", execution.id, execution.epoch, execution.executorId); execution.leaseTokenHash = hashText(lease);
            execution.updatedAt = System.currentTimeMillis(); mapper.updateExecution(execution);
            String from = work.lifecycleState; tasks.advance(work, "RUNNING", "Mac已领取，准备解析任务模板");
            var claimDetail = JSONObject.of("executorId", request.executorId());
            if (acceptanceRun != null) { claimDetail.put("acceptanceRunId", acceptanceRun); }
            tasks.record(work, "CLAIMED", "EXECUTOR", request.executorId(), "claim:" + execution.id, hash(request),
                    claimDetail, tasks.receipt(work, "claim:" + execution.id, "CLAIMED", null), from);
            return assignment(execution, lease);
        } finally { if (!deferred) { dispatchLock.unlock(); } }
    }
    private String exactClaimRun(TaskCenterModels.Claim request, List<TaskCenterModels.ProductionCapability> production,
            String taskId, String submissionId) {
        check(TaskCenterOnlineAcceptance.uuid(taskId) && TaskCenterOnlineAcceptance.uuid(submissionId) && !production.isEmpty()
                && "task-center/v1".equals(request.protocolVersion())
                && List.of("TASK_EXECUTION").equals(request.acceptedKinds()),
                "准确领取须绑定已冻结的实际制作能力及准确任务和提交", 400);
        if (access.isDedicatedDevelopmentBinding()) {
            check(!testRunId.isBlank() && testRunId.equals(assets.validateTestRunId(testRunId)),
                    "准确任务领取要求本地测试模式", 403);
            return null;
        }
        check(testRunId.isBlank(), "线上验收不可复用隔离测试模式", 403);
        String run = access.onlineAcceptanceRun(taskId, submissionId);
        check(run != null, "准确任务和提交未登记在当前线上验收批次", 403);
        return run;
    }

    /** Claim response reconciliation only; returns persisted lease identity without renewal or execution. */
    @Transactional(readOnly=true)
    public TaskCenterModels.Assignment current(String executorId) {
        access.worker(executorId); var task = mapper.inFlightExecution(executorId); var draft = mapper.inFlightDraft(executorId);
        check(task == null || draft == null, "发现多个在途assignment，请人工核对", 409);
        if (task != null) {
            var work = mapper.work(task.workOrderId);
            check(TaskCenterAccess.permitsWorkerExecution(access, work, task) && "RUNNING".equals(work.lifecycleState), "执行归属或状态不符", 403);
            String token = token("TASK_EXECUTION", task.id, task.epoch, executorId);
            check(equal(task.leaseTokenHash, hashText(token)), "当前签发配置与原租约不符，请人工核对", 409); return assignment(task, token);
        }
        if (draft != null) {
            check(access.workerOwner().equals(mapper.ownerUsername(draft.ownerUserId)), "草稿归属不符", 403);
            String token = draftToken(draft); check(equal(draft.leaseTokenHash, hashText(token)), "当前签发配置与原草稿租约不符，请人工核对", 409);
            return draftAssignment(draft, token);
        }
        return null;
    }
    @Transactional
    public TaskCenterModels.Assignment heartbeat(String id, TaskCenterModels.LeaseRequest request, boolean recover) {
        var context = locked(id, request.lease()); lease(context, request.lease(), recover); input(context.execution, request.inputHash());
        if (context.execution.resolvedInputHash != null) { check(Objects.equals(context.execution.resolvedInputHash, request.resolvedInputHash()), "解析输入依据已变化", 409); }
        context.execution.leaseUntil = System.currentTimeMillis() + leaseMillis; context.execution.updatedAt = System.currentTimeMillis(); mapper.updateExecution(context.execution);
        return assignment(context.execution, request.lease().leaseToken());
    }
    @Transactional
    public TaskCenterModels.EventReceipt progress(String id, TaskCenterModels.Progress request) {
        var context = locked(id, request.lease()); var repeated = repeated(context.execution, request.lease(), request.eventKey(), request);
        if (repeated != null) { return repeated; } lease(context, request.lease(), false); input(context.execution, request.inputHash()); sequence(context.execution, request.sequence());
        if ("INPUT_RESOLVED".equals(request.stage())) {
            validation.resolved(context.execution, request.resolvedInputSnapshot(), request.resolvedInputHash(), envelope(context.execution));
            context.execution.resolvedInputSnapshotJson = canonical(request.resolvedInputSnapshot()); context.execution.resolvedInputHash = request.resolvedInputHash();
            context.execution.resolutionJson = canonical(request.resolvedInputSnapshot().get("templateResolution"));
        } else { check(context.execution.resolvedInputHash != null && Objects.equals(context.execution.resolvedInputHash, request.resolvedInputHash()), "执行前须先冻结解析输入", 409); }
        String from = context.work.lifecycleState; context.execution.lastSequence = number(request.sequence()); context.execution.updatedAt = System.currentTimeMillis(); mapper.updateExecution(context.execution);
        tasks.advance(context.work, "RUNNING", request.message() == null ? request.stage() : request.message());
        return saveEvent(context, request.eventKey(), request.sequence(), request, request.stage() == null ? "PROGRESS" : request.stage(), from, null);
    }
    @Transactional
    public TaskCenterModels.EventReceipt checkpoint(String id, TaskCenterModels.AgentCheckpoint request) {
        var context = locked(id, request.lease());
        var repeat = repeated(context.execution, request.lease(), request.eventKey(), request);
        if (repeat != null) { return repeat; }
        runnerEvent(context, request.lease(), request.inputHash(), request.resolvedInputHash(), request.sequence());
        check(List.of("READY", "TOOL_INTENT", "TOOL_RECEIPT", "CHECKPOINT", "UNKNOWN_WRITE", "INTERRUPTED")
                .contains(request.checkpointKind()), "执行检查点类型无效", 400);
        var summary = request.summary();
        check(summary != null && !summary.isEmpty() && summary.size() <= 16
                && summary.entrySet().stream().allMatch(entry -> checkpointField(entry.getKey(), entry.getValue())),
                "检查点只允许受控标识与摘要", 400);
        context.execution.lastSequence = number(request.sequence());
        context.execution.updatedAt = System.currentTimeMillis();
        mapper.updateExecution(context.execution);
        return saveEvent(context, request.eventKey(), request.sequence(), request, null, context.work.lifecycleState, null);
    }

    @Transactional
    public TaskCenterModels.EventReceipt requestInput(String id, TaskCenterModels.InputRequest request) {
        var context = locked(id, request.lease());
        var repeat = repeated(context.execution, request.lease(), request.eventKey(), request);
        if (repeat != null) { return repeat; }
        runnerEvent(context, request.lease(), request.inputHash(), request.resolvedInputHash(), request.sequence());
        validateInputRequest(request);
        context.execution.lastSequence = number(request.sequence());
        String from = context.work.lifecycleState;
        tasks.advance(context.work, "RUNNING", "需要补充信息，填写后开始新一轮");
        var receipt = saveEvent(context, request.eventKey(), request.sequence(), request, "INPUT_REQUESTED", from, null);
        context.execution.state = "WAITING_INPUT";
        context.execution.epoch++;
        context.execution.leaseUntil = 0;
        context.execution.updatedAt = System.currentTimeMillis();
        mapper.updateExecution(context.execution);
        return receipt;
    }

    private void runnerEvent(Context context, TaskCenterModels.Lease lease, String inputHash, String resolvedHash, String sequence) {
        lease(context, lease, false);
        input(context.execution, inputHash);
        check(Objects.equals(context.execution.resolvedInputHash, resolvedHash), "解析输入依据已变化", 409);
        sequence(context.execution, sequence);
    }

    private boolean checkpointField(String key, Object value) {
        if (value == null) { return false; }
        if (List.of("localSequence", "ledgerSequence").contains(key)) {
            return value instanceof Integer || value instanceof Long;
        }
        if (List.of("digest", "payloadDigest", "checkpointHash", "evidenceHash", "requestHash", "resultDigest").contains(key)) {
            return value instanceof String s && s.matches("[a-f0-9]{64}");
        }
        return List.of("runId", "threadId", "turnId", "callId", "toolName", "operationKey", "decision", "evidenceRef", "schemaVersion").contains(key)
                && value instanceof String s && s.matches("[A-Za-z0-9_.:/-]{1,128}") && !s.startsWith("/") && !s.contains("..") && !s.contains("://");
    }

    private void validateInputRequest(TaskCenterModels.InputRequest request) {
        key(request.requestId());
        check(request.resumeCheckpointHash() != null && request.resumeCheckpointHash().matches("[a-f0-9]{64}"),
                "缺少有效封存检查点摘要", 400);
        check(logicalRefs(request.contextRefs(), 30), "问题上下文只允许本轮逻辑引用", 400);
        var questions = request.questions();
        check(questions != null && !questions.isEmpty() && questions.size() <= 10, "请提供1到10个具体补充问题", 400);
        var ids = new java.util.HashSet<String>();
        for (var question : questions) {
            check(question != null && question.id() != null && ids.add(key(question.id())) && question.prompt() != null
                    && !question.prompt().isBlank() && question.prompt().length() <= 1000
                    && logicalRefs(question.requiredEvidence(), 10), "补充问题无效", 400);
            var options = question.options();
            check(options == null || options.size() <= 20 && options.stream().allMatch(option ->
                    option != null && !option.isBlank() && option.length() <= 120)
                    && options.stream().distinct().count() == options.size(), "补充问题选项无效", 400);
        }
    }

    private boolean logicalRefs(List<String> refs, int max) {
        return refs == null || refs.size() <= max && refs.stream().allMatch(ref -> ref != null
                && ref.matches("[A-Za-z0-9_.:-]{1,128}") && !ref.contains(".."));
    }

    @Transactional
    public TaskCenterModels.EventReceipt result(String id, TaskCenterModels.ResultRequest request) {
        var context = locked(id, request.lease()); var repeated = repeated(context.execution, request.lease(), request.eventKey(), request);
        if (repeated != null) { return repeated; } lease(context, request.lease(), false); input(context.execution, request.inputHash()); sequence(context.execution, request.sequence());
        check(context.execution.resolvedInputHash != null && context.execution.resolvedInputHash.equals(request.resolvedInputHash()), "成品必须绑定已冻结解析输入", 409);
        var files = validation.manifest(context.work, context.execution, request.manifest(), request.manifestHash());
        var queued = mapper.queuedContinuation(context.work.id);
        var result = new TaskCenterRows.Result(); result.id = id(); result.workOrderId = context.work.id; result.submissionId = context.execution.submissionId;
        result.executionId = context.execution.id; result.resultVersion = (int)mapper.countResults(context.work.id) + 1;
        result.summaryJson = canonical(JSONObject.of("message", "Mac成品已回传，等待用户确认", "fileCount", files.size()));
        result.knowledgeReceiptJson = canonical(request.manifest().raw().get("knowledgeReceipt")); result.manifestVersion = "task-manifest/v1";
        result.manifestJson = canonical(request.manifest().raw()); result.manifestHash = request.manifestHash(); result.createdAt = System.currentTimeMillis();
        result.productWorkId = request.manifest().knowledgeReceipt().productWorkId();
        result.productVersionId = request.manifest().knowledgeReceipt().productVersionId();
        mapper.insertResult(result);
        for (var file : files) {
            var row = new TaskCenterRows.FileRow(); row.id = file.fileId(); row.resultSetId = result.id; row.sheetId = "BUNDLE"; row.copyIndex = 1;
            row.role = file.role(); row.productId = file.productId() == null ? null : number(file.productId()); row.assetId = number(file.assetId());
            row.fileName = file.name(); row.contentType = file.contentType(); row.sha256 = file.sha256(); row.fileSize = file.size(); row.pageCount = file.pageCount(); row.seq = file.order(); mapper.insertFile(row);
        }
        for (var file : files) { if (file.answerForFileId() != null) { mapper.linkAnswer(file.fileId(), file.answerForFileId()); } }
        var knowledge = request.manifest().knowledgeReceipt();
        if (knowledge.questionIds() != null) { for (String question : knowledge.questionIds().stream().distinct().toList()) { mapper.insertKnowledge(id(), result.id, number(question), null); } }
        if (knowledge.sourceIds() != null) { for (String source : knowledge.sourceIds().stream().distinct().toList()) { mapper.insertKnowledge(id(), result.id, null, number(source)); } }
        context.execution.lastSequence = number(request.sequence()); context.execution.state = "RETURNED"; context.execution.leaseUntil = 0; context.execution.updatedAt = System.currentTimeMillis(); mapper.updateExecution(context.execution);
        String from = context.work.lifecycleState; context.work.currentResultId = result.id; tasks.advance(context.work, "AWAITING_CONFIRMATION", "成品已就绪，请预览后确认或提出修改");
        var safe = TaskCenterTaskService.safe(request);
        tasks.record(context.work, "RESULT_RETURNED", "EXECUTOR", context.execution.executorId,
                "result:"+hashText(context.execution.id+":"+context.execution.epoch+":"+request.eventKey()), hash(safe), safe,
                tasks.receipt(context.work, request.eventKey(), "RESULT_RETURNED", null), from);
        continuations.activateQueued(context.work, result, queued);
        return saveEvent(context, request.eventKey(), request.sequence(), request, null, from, result);
    }
    @Transactional
    public TaskCenterModels.EventReceipt failure(String id, TaskCenterModels.Failure request) {
        var context = locked(id, request.lease()); var repeated = repeated(context.execution, request.lease(), request.eventKey(), request);
        if (repeated != null) { return repeated; } lease(context, request.lease(), false); input(context.execution, request.inputHash()); sequence(context.execution, request.sequence());
        if (context.execution.resolvedInputHash != null) { check(context.execution.resolvedInputHash.equals(request.resolvedInputHash()), "解析输入依据不符", 409); }
        context.execution.lastSequence = number(request.sequence()); context.execution.state = "FAILED"; context.execution.leaseUntil = 0; context.execution.updatedAt = System.currentTimeMillis(); mapper.updateExecution(context.execution);
        String from = context.work.lifecycleState; context.work.terminationReason = "FAILED"; tasks.advance(context.work, "TERMINATED", request.message());
        return saveEvent(context, request.eventKey(), request.sequence(), request, "TERMINATED", from, null);
    }
    public TaskCenterModels.EventView event(String id, String key) {
        var execution = mapper.execution(id); check(execution != null, "执行不存在", 404); access.worker(execution.executorId);
        check(TaskCenterAccess.permitsWorkerExecution(access, mapper.work(execution.workOrderId), execution), "执行归属不符", 403);
        var row = mapper.eventByKey(id, TaskCenterJson.key(key)); check(row != null, "事件不存在", 404);
        var receipt = object(row.payloadJson).getObject("receipt", TaskCenterModels.EventReceipt.class);
        return new TaskCenterModels.EventView(receipt.executionId(), receipt.eventKey(), receipt.decision(), receipt.sequence(), receipt.state(), receipt.resultId(), receipt.resultVersion(), row.payloadHash);
    }
    public TaskCenterModels.OutputAsset upload(String id, TaskCenterModels.LeaseRequest request, String operationKey, MultipartFile file) throws java.io.IOException {
        access.worker(request.lease().executorId()); var execution = mapper.execution(id); check(execution != null, "执行不存在", 404);
        var work = mapper.work(execution.workOrderId);
        check(TaskCenterAccess.permitsWorkerExecution(access, work, execution), "执行归属不符", 403);
        var context = new Context(work, execution); lease(context, request.lease(), false); input(execution, request.inputHash());
        var spec = envelope(execution).getJSONObject("spec");
        boolean privateResult = TaskCenterGradingAssets.enabled(work, spec) || TaskCenterScienceVariant.enabled(work, spec)
                || TaskCenterCompatibility.enabled(work, spec);
        if (privateResult) { TaskCenterGradingAssets.checkUploadKey(operationKey); }
        String purpose = privateResult ? com.ruoyi.knowledge.storage.TaskPrivateAssetPurpose.RESULT : "PRODUCT_ORIGINAL";
        String external = TaskCenterGradingAssets.externalKey(id, operationKey);
        var asset = assets.uploadBytesForOwner(file.getBytes(), file.getOriginalFilename(), file.getContentType(), purpose,
                testRunId.isBlank() ? null : testRunId, external, work.ownerUsername);
        return new TaskCenterModels.OutputAsset(String.valueOf(asset.getAssetId()), asset.getContentType(), asset.getFileSize(), asset.getSha256(), asset.getOriginalName(), null);
    }
    TaskCenterModels.Assignment draftAssignment(TaskCenterRows.Draft row, String token) {
        var payload = new TaskCenterModels.DraftPayload(row.id, row.draftRevision, row.requestHash, TaskCenterDraftService.messages(row), row.ownerUserId, TaskCenterProductReference.current(row));
        return new TaskCenterModels.Assignment("DRAFT_TRIAGE", row.id, new TaskCenterModels.Lease(row.executorId, String.valueOf(row.epoch), token), row.leaseUntil, String.valueOf(row.lastSequence + 1), payload);
    }
    public String draftToken(TaskCenterRows.Draft draft) { return token("DRAFT_TRIAGE", draft.id, draft.epoch, draft.executorId); }
    private TaskCenterModels.Assignment assignment(TaskCenterRows.Execution execution, String token) {
        var submission=mapper.submission(execution.submissionId); var work=mapper.work(execution.workOrderId);
        var payload = new TaskCenterModels.TaskPayload(execution.workOrderId, execution.submissionId, execution.id, execution.attemptNo,
                execution.inputHash, envelope(submission), execution.resolvedInputHash, object(execution.resolvedInputSnapshotJson),
                new TaskCenterModels.HistoryRef(work.id,work.parentTaskId,work.relationType), TaskCenterContinuationService.context(submission), inputs.files(work,submission),
                referenceFiles(object(submission.configJson)), work.ownerUserId);
        return new TaskCenterModels.Assignment("TASK_EXECUTION", execution.id,
                new TaskCenterModels.Lease(execution.executorId, String.valueOf(execution.epoch), token), execution.leaseUntil,
                String.valueOf(execution.lastSequence + 1), payload, lastCheckpoint(execution));
    }
    private JSONObject lastCheckpoint(TaskCenterRows.Execution execution) {
        if (execution.lastSequence == 0) { return null; }
        var event = mapper.latestCheckpoint(execution.id, execution.epoch);
        if (event == null) { return null; }
        var request = object(event.payloadJson).getJSONObject("request");
        return JSONObject.of("eventKey", event.eventKey, "sequence", Long.toString(event.sequence), "payloadHash", event.payloadHash,
                "checkpointKind", request.getString("checkpointKind"), "summary", request.getJSONObject("summary"));
    }

    @Transactional
    public TaskCenterModels.ReferenceFile referenceFile(String id, String refId, TaskCenterModels.LeaseRequest request) {
        var context = locked(id, request.lease());
        lease(context, request.lease(), false);
        input(context.execution, request.inputHash());
        check(Objects.equals(context.execution.resolvedInputHash, request.resolvedInputHash()), "解析输入依据已变化", 409);
        var submission = mapper.submission(context.execution.submissionId);
        check(submission != null && context.work.ownerUserId.equals(submission.ownerUserId), "参考提交归属不符", 403);
        var file = referenceFiles(object(submission.configJson)).stream().filter(item -> item.referenceId().equals(refId)).findFirst().orElse(null);
        check(file != null, "资源不在本轮冻结参考中", 403);
        var found = mapper.assets(List.of(number(file.assetId())));
        check(!found.isEmpty() && "READY".equals(found.get(0).status), "冻结参考资产不可用", 404);
        var asset = found.get(0);
        check(Objects.equals(file.sha256(), asset.sha256) && file.size() == asset.fileSize
                && Objects.equals(file.contentType(), asset.contentType), "冻结参考资产已变化", 409);
        return file;
    }

    private List<TaskCenterModels.ReferenceFile> referenceFiles(JSONObject spec) {
        var files = new java.util.ArrayList<TaskCenterModels.ReferenceFile>();
        for (String key : List.of("materialTemplateSnapshot", "referenceProductSnapshot")) {
            var snapshot = spec.getJSONObject(key);
            var items = snapshot == null ? null : snapshot.getList("referenceFiles", TaskCenterModels.ReferenceFile.class);
            if (items != null) { files.addAll(items); }
        }
        return files;
    }

    private JSONObject envelope(TaskCenterRows.Execution execution) {
        return envelope(mapper.submission(execution.submissionId));
    }
    private JSONObject envelope(TaskCenterRows.Submission submission) {
        var basis = submission.basedOnResultId == null ? null : mapper.result(submission.basedOnResultId);
        return TaskCenterJson.input(object(submission.configJson), array(submission.feedbackSnapshotJson), basis);
    }
    TaskCenterRows.Work authorizeTeachingArchive(String id, TaskCenterTeachingArchiveRequest request) {
        var context = locked(id, request.lease());
        lease(context, request.lease(), false);
        input(context.execution, request.inputHash());
        var work = context.work;
        // locked() already binds the execution to the normal worker owner or exact acceptance lane.
        check(testRunId.isBlank(), "此归档入口只接收正式执行", 403);
        check(Objects.equals(context.execution.submissionId, work.currentSubmissionId)
                        && request.resolvedInputHash() != null
                        && request.resolvedInputHash().equals(context.execution.resolvedInputHash),
                "归档须绑定本轮准确提交及解析输入", 409);
        return work;
    }

    private Context locked(String id, TaskCenterModels.Lease lease) {
        check(lease != null, "缺少执行租约", 400); access.worker(lease.executorId());
        var first = mapper.execution(id); check(first != null, "执行不存在", 404);
        var work = mapper.lockWork(first.workOrderId); var execution = mapper.lockExecution(id);
        check(TaskCenterAccess.permitsWorkerExecution(access, work, execution), "执行归属不符", 403);
        return new Context(work, execution);
    }
    private void lease(Context context, TaskCenterModels.Lease lease, boolean recover) {
        access.worker(lease.executorId()); var execution = context.execution;
        check(Objects.equals(execution.executorId, lease.executorId()) && execution.epoch == number(lease.epoch())
                && equal(execution.leaseTokenHash, hashText(lease.leaseToken())), "执行租约或代次无效", 409);
        check(context.work.currentExecutionId.equals(execution.id) && "RUNNING".equals(execution.state) && "RUNNING".equals(context.work.lifecycleState), "本执行已被封口", 409);
        check(recover || execution.leaseUntil > System.currentTimeMillis(), "租约过期，请原Mac显式恢复", 410);
    }
    private void input(TaskCenterRows.Execution execution, String inputHash) { check(Objects.equals(execution.inputHash, inputHash), "输入哈希不符", 409); }
    private void sequence(TaskCenterRows.Execution execution, String sequence) { check(number(sequence) == execution.lastSequence + 1, "事件序号不连续", 409); }
    private TaskCenterModels.EventReceipt repeated(TaskCenterRows.Execution execution, TaskCenterModels.Lease lease, String key, Object request) {
        TaskCenterJson.key(key); check(Objects.equals(execution.executorId, lease.executorId()) && equal(execution.leaseTokenHash, hashText(lease.leaseToken())), "执行身份无效", 403);
        var old = mapper.event(execution.id, number(lease.epoch()), key);
        if (old == null) { return null; } check(old.payloadHash.equals(hash(TaskCenterTaskService.safe(request))), "事件键已绑定其他内容", 409);
        return object(old.payloadJson).getObject("receipt", TaskCenterModels.EventReceipt.class);
    }
    private TaskCenterModels.EventReceipt saveEvent(Context context, String key, String sequence, Object request, String action,
            String from, TaskCenterRows.Result result) {
        var receipt = new TaskCenterModels.EventReceipt(context.execution.id, key, "APPLIED", sequence, context.work.lifecycleState,
                result == null ? null : result.id, result == null ? null : result.resultVersion);
        var safe = TaskCenterTaskService.safe(request); var row = new TaskCenterRows.Event(); row.id = id(); row.executionId = context.execution.id;
        row.epoch = context.execution.epoch; row.eventKey = key; row.sequence = number(sequence); row.payloadHash = hash(safe);
        row.payloadJson = canonical(JSONObject.of("request", safe, "receipt", receipt)); row.decision = "APPLIED"; row.resultId = result == null ? null : result.id; row.receivedAt = System.currentTimeMillis(); mapper.insertEvent(row);
        if (action != null) { tasks.record(context.work, action, "EXECUTOR", context.execution.executorId,
                "event:" + hashText(context.execution.id + ":" + context.execution.epoch + ":" + key), row.payloadHash, safe,
                tasks.receipt(context.work, key, action, null), from); } return receipt;
    }
    private boolean equal(String a, String b) { return a != null && b != null && MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8)); }
    private String token(String kind, String id, long epoch, String executor) {
        try {
            var mac = javax.crypto.Mac.getInstance("HmacSHA256"); mac.init(new javax.crypto.spec.SecretKeySpec(leaseSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return java.util.HexFormat.of().formatHex(mac.doFinal((kind + "\n" + id + "\n" + epoch + "\n" + executor).getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.GeneralSecurityException ex) { throw new IllegalStateException("租约签发失败", ex); }
    }
    private record Context(TaskCenterRows.Work work, TaskCenterRows.Execution execution) { }
}
