package com.ruoyi.knowledge.taskcenter;

import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.knowledge.taskcenter.mapper.TaskCenterMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.*;

/** Exact operator intervention; never treats a technical retry as a user answer. */
@Service
@ConditionalOnProperty(prefix = "knowledge.task-center", name = "enabled", havingValue = "true")
public class TaskCenterTechnicalRetryService {
    private static final String ACTION = "TECHNICAL_RETRY";
    private static final String PERMIT = "technical-retry-permit.sha256";
    private static final String COMPAT_TOOL_FAILURE = "MAC_COMPAT_TOOL_FAILED";
    private static final String COMPAT_HANDLER_FAILURE = "MAC_HANDLER_FAILED";
    private final TaskCenterMapper mapper;
    private final TaskCenterTaskService tasks;
    private final TaskCenterCatalog catalog;
    private final TaskCenterAccess access;
    private final Path permitPath;

    public TaskCenterTechnicalRetryService(TaskCenterMapper mapper, TaskCenterTaskService tasks, TaskCenterCatalog catalog,
            TaskCenterAccess access, @Value("${knowledge.task-center.production-registry:}") String registry) {
        this.mapper = mapper;
        this.tasks = tasks;
        this.catalog = catalog;
        this.access = access;
        this.permitPath = registry == null || registry.isBlank() ? null : Path.of(registry).resolveSibling(PERMIT);
    }

    @Transactional
    public TaskCenterModels.Receipt retry(String executionId, TaskCenterTechnicalRetryRequest command) {
        access.worker(command.executorId());
        check(TaskCenterOnlineAcceptance.uuid(executionId) && TaskCenterOnlineAcceptance.uuid(command.taskId())
                        && TaskCenterOnlineAcceptance.uuid(command.submissionId()) && sha(command.inputHash())
                        && sha(command.resolvedInputHash()) && sha(command.requestHash()) && sha(command.questionHash())
                        && TaskCenterProductionRegistry.valid(command.targetCapability()),
                "技术重试必须绑定准确的任务、执行及冻结摘要", 400);
        String operation = key(command.operationKey());
        var boundCommand = boundCommand(command);
        String intent = hash(JSONObject.of("executionId", executionId, "command", boundCommand));
        var work = mapper.lockWork(command.taskId());
        var old = mapper.lockExecution(executionId);
        check(work != null && old != null && "task-center/v1".equals(work.protocolVersion)
                        && work.id.equals(old.workOrderId) && access.workerOwner().equals(work.ownerUsername)
                        && command.executorId().equals(old.executorId) && command.submissionId().equals(old.submissionId),
                "技术重试不在执行端绑定的原任务范围", 403);
        var repeated = mapper.action(work.id, "EXECUTOR", command.executorId(), operation);
        if (repeated != null) {
            check(ACTION.equals(repeated.actionType) && intent.equals(repeated.requestHash), "操作键已绑定其他内容", 409);
            return read(repeated.responseJson, TaskCenterModels.Receipt.class);
        }
        check(permits(intent), "当前执行未获明确的技术重试授权", 403);
        tasks.version(work, command.expectedRowVersion());
        boolean waiting = "RUNNING".equals(work.lifecycleState) && "WAITING_INPUT".equals(old.state);
        boolean failed = "TERMINATED".equals(work.lifecycleState) && "FAILED".equals(work.terminationReason)
                && "FAILED".equals(old.state);
        check(executionId.equals(work.currentExecutionId) && command.submissionId().equals(work.currentSubmissionId)
                        && (waiting || failed) && old.leaseUntil == 0 && command.inputHash().equals(old.inputHash)
                        && command.resolvedInputHash().equals(old.resolvedInputHash),
                "原执行状态或冻结输入已变化", 409);
        check(command.sourceAssetId() == null || failed, "原件读图提示仅用于精确恢复已失败执行", 409);
        check(mapper.countQueuedContinuationForRetry(work.id, old.submissionId) == 0 && mapper.countExecutionResults(old.id) == 0,
                "已有续作要求或结果，不能自动技术重试", 409);

        var prior = mapper.submission(old.submissionId);
        check(prior != null && work.id.equals(prior.workOrderId) && work.ownerUserId.equals(prior.ownerUserId)
                        && prior.revision == work.revision && command.inputHash().equals(prior.inputHash),
                "原提交归属或版本已变化", 409);
        var spec = object(prior.configJson);
        check(TaskCenterCompatibility.enabled(work, spec), "此入口只恢复本人通用制作执行", 409);
        var target = catalog.compatibility(work.taskType, work.ownerUsername);
        check(command.targetCapability().equals(target), "目标制作能力未登记或已变化", 409);
        String retryReason;
        if (waiting) {
            verifyWaiting(work, old, command);
            retryReason = "MISCLASSIFIED_MACHINE_FAILURE";
        } else {
            retryReason = verifyFailure(work, old, command);
        }
        return requeue(work, prior, old, spec, target, command, boundCommand, intent, waiting, retryReason);
    }

    private static JSONObject boundCommand(TaskCenterTechnicalRetryRequest command) {
        String id = command.sourceAssetId();
        String guidance = command.sourceGuidance();
        check((id == null) == (guidance == null), "原件ID与已核实的读图提示须同时提供", 400);
        if (id != null) {
            check(id.matches("[1-9][0-9]{0,18}") && !guidance.isBlank() && guidance.codePointCount(0, guidance.length()) <= 600
                            && guidance.codePoints().noneMatch(cp -> Character.isISOControl(cp) || Character.getType(cp) == Character.FORMAT
                                    || Character.getType(cp) == Character.LINE_SEPARATOR || Character.getType(cp) == Character.PARAGRAPH_SEPARATOR),
                    "原件读图提示须为最多600字的单行内容", 400);
        }
        var body = object(canonical(command));
        if (id == null) {
            // Omitted optional fields must not change the digest of a previously applied command.
            body.remove("sourceAssetId");
            body.remove("sourceGuidance");
        }
        return body;
    }

    private void verifyWaiting(TaskCenterRows.Work work, TaskCenterRows.Execution old, TaskCenterTechnicalRetryRequest command) {
        var action = mapper.currentInputRequest(work.id, old.id);
        check(action != null && "EXECUTOR".equals(action.actorKind) && old.executorId.equals(action.actorId)
                        && old.submissionId.equals(action.submissionId) && command.requestHash().equals(action.requestHash),
                "原等待请求或执行归属已变化", 409);
        var request = object(action.requestJson);
        var event = mapper.eventByKey(old.id, "input-" + old.id);
        check(request != null && command.requestHash().equals(hash(request)) && event != null
                        && "APPLIED".equals(event.decision) && event.epoch == old.epoch - 1
                        && event.sequence == old.lastSequence && command.requestHash().equals(event.payloadHash)
                        && ("input-" + old.id).equals(command.requestId())
                        && command.requestId().equals(request.getString("requestId"))
                        && command.requestId().equals(request.getString("eventKey"))
                        && command.inputHash().equals(request.getString("inputHash"))
                        && command.resolvedInputHash().equals(request.getString("resolvedInputHash"))
                        && sha(request.getString("resumeCheckpointHash")),
                "找不到匹配的封存等待事件", 409);
        var questions = request.getJSONArray("questions");
        var question = questions != null && questions.size() == 1 ? questions.getJSONObject(0) : null;
        check(question != null && "required-input".equals(question.getString("id"))
                        && question.getString("prompt") != null
                        && command.questionHash().equals(hashText(question.getString("prompt")))
                        && Boolean.TRUE.equals(question.get("allowAttachments"))
                        && empty(question.getJSONArray("options")) && empty(question.getJSONArray("requiredEvidence"))
                        && empty(request.getJSONArray("contextRefs")),
                "原等待提示与批准修复的机器故障不符", 409);
    }

    private String verifyFailure(TaskCenterRows.Work work, TaskCenterRows.Execution old, TaskCenterTechnicalRetryRequest command) {
        String failureKey = "failure-" + old.id;
        check(failureKey.equals(command.requestId()), "技术重试没有绑定准确的故障事件", 409);
        var event = mapper.event(old.id, old.epoch, failureKey);
        check(event != null && "APPLIED".equals(event.decision) && event.sequence == old.lastSequence
                        && event.resultId == null && command.requestHash().equals(event.payloadHash),
                "找不到匹配的封存故障事件", 409);
        var data = object(event.payloadJson);
        var request = data == null ? null : data.getJSONObject("request");
        var receipt = data == null ? null : data.getJSONObject("receipt");
        String reason = request == null ? null : request.getString("reasonCode");
        check(request != null && receipt != null && command.requestHash().equals(hash(request))
                        && failureKey.equals(request.getString("eventKey"))
                        && command.inputHash().equals(request.getString("inputHash"))
                        && command.resolvedInputHash().equals(request.getString("resolvedInputHash"))
                        && (COMPAT_TOOL_FAILURE.equals(reason) || COMPAT_HANDLER_FAILURE.equals(reason))
                        && request.getString("message") != null && request.getString("message").equals(work.stageMessage)
                        && command.questionHash().equals(hashText(request.getString("message")))
                        && "TERMINATED".equals(receipt.getString("state")),
                "原故障内容与批准修复的兼容制作工具故障不符", 409);
        String operation = "event:" + hashText(old.id + ":" + old.epoch + ":" + failureKey);
        var action = mapper.action(work.id, "EXECUTOR", old.executorId, operation);
        check(action != null && "TERMINATED".equals(action.actionType) && "TERMINATED".equals(action.toState)
                        && old.id.equals(action.executionId) && old.submissionId.equals(action.submissionId)
                        && action.sequence == work.lastActionSequence && action.taskVersion == work.rowVersion
                        && command.requestHash().equals(action.requestHash)
                        && command.requestHash().equals(hash(object(action.requestJson))),
                "原故障审计已变化", 409);
        return reason;
    }

    private TaskCenterModels.Receipt requeue(TaskCenterRows.Work work, TaskCenterRows.Submission prior, TaskCenterRows.Execution old,
            JSONObject spec, TaskCenterModels.ProductionCapability target, TaskCenterTechnicalRetryRequest command,
            JSONObject boundCommand, String intent, boolean waiting, String retryReason) {
        var feedback = array(prior.feedbackSnapshotJson);
        var basis = prior.basedOnResultId == null ? null : mapper.result(prior.basedOnResultId);
        var envelope = input(spec, feedback, basis);
        var resolved = object(old.resolvedInputSnapshotJson);
        check((prior.basedOnResultId == null || basis != null) && prior.inputHash.equals(hash(envelope))
                        && resolved != null && old.resolvedInputHash.equals(hash(resolved))
                        && canonical(envelope).equals(canonical(resolved.get("inputEnvelope"))),
                "原始冻结快照无法完整核对", 409);
        verifySourceAssets(work, spec, resolved);
        var previousRef = spec.getJSONObject("productionCapabilityRef");
        var nextSpec = new JSONObject(spec);
        nextSpec.put("productionCapabilityRef", target);
        if (command.sourceAssetId() != null) { nextSpec.put("verifiedSourceGuidance", sourceGuidance(command, spec, resolved)); }
        work.revision++;
        var next = tasks.submission(work, nextSpec, feedback, basis, "technical:" + hashText(work.id + ":" + command.operationKey()), intent);
        next.templateSnapshotJson = prior.templateSnapshotJson;
        next.layoutVersionId = prior.layoutVersionId;
        var execution = tasks.execution(work, next, mapper.maxAttempt(work.id) + 1);

        if (waiting) {
            old.state = "SUPERSEDED";
            old.epoch++;
            old.leaseUntil = 0;
            old.leaseTokenHash = null;
            old.updatedAt = System.currentTimeMillis();
            mapper.updateExecution(old);
        }
        mapper.insertSubmission(next);
        tasks.insertAssets(next.id, TaskCenterModels.Spec.fromJson(nextSpec));
        mapper.insertExecution(execution);
        work.currentSubmissionId = next.id;
        work.currentExecutionId = execution.id;
        String from = work.lifecycleState;
        work.terminationReason = null;
        tasks.advance(work, "PENDING", "已按原要求恢复制作，等待Mac领取，无需补充");
        var detail = JSONObject.of("reasonCode", retryReason, "command", boundCommand,
                "originalExecutionId", old.id, "originalSubmissionId", prior.id, "originalCapability", previousRef,
                "retryInputHash", next.inputHash);
        return tasks.record(work, ACTION, "EXECUTOR", command.executorId(), command.operationKey(), intent, detail,
                tasks.receipt(work, command.operationKey(), ACTION, null), from);
    }

    private JSONObject sourceGuidance(TaskCenterTechnicalRetryRequest command, JSONObject spec, JSONObject resolved) {
        String id = command.sourceAssetId();
        var attachments = spec.getList("attachments", TaskCenterModels.InputAsset.class);
        var original = attachments == null ? null : attachments.stream().filter(ref -> id.equals(ref.assetId())).findFirst().orElse(null);
        var sourceRead = resolved.getJSONObject("sourceRead");
        var frozen = sourceRead == null ? null : sourceRead.getJSONArray("inputFiles");
        var read = sourceRead == null ? null : sourceRead.getJSONArray("files");
        check(original != null && frozen != null && read != null && original.order() > 0 && original.order() <= frozen.size()
                        && original.order() <= read.size(), "读图提示未绑定本轮冻结的本人原件", 409);
        var expected = frozen.getJSONObject(original.order() - 1);
        var evidence = read.getJSONObject(original.order() - 1);
        check(expected != null && evidence != null && id.equals(expected.getString("assetId")) && id.equals(evidence.getString("assetId"))
                        && Boolean.TRUE.equals(evidence.get("bytesVerified")) && sha(expected.getString("sha256"))
                        && expected.getString("sha256").equals(evidence.getString("sha256"))
                        && Objects.equals(expected.getLong("size"), evidence.getLong("size"))
                        && Objects.equals(expected.getString("contentType"), evidence.getString("contentType")),
                "读图提示未绑定本轮已验原件字节", 409);
        return JSONObject.of("assetId", id, "guidance", command.sourceGuidance(), "origin", "TECHNICAL_SOURCE_VERIFICATION");
    }

    private void verifySourceAssets(TaskCenterRows.Work work, JSONObject spec, JSONObject resolved) {
        var attachments = spec.getList("attachments", TaskCenterModels.InputAsset.class);
        if (attachments == null || attachments.isEmpty()) { return; }
        var sources = resolved.getJSONObject("sourceRead");
        var snapshots = sources == null ? null : sources.getJSONArray("inputFiles");
        check(snapshots != null && snapshots.size() == attachments.size(), "原附件快照不完整", 409);
        var assets = mapper.assets(attachments.stream().map(ref -> number(ref.assetId())).toList());
        for (int i = 0; i < attachments.size(); i++) {
            var id = attachments.get(i).assetId();
            var asset = assets.stream().filter(a -> id.equals(String.valueOf(a.assetId))).findFirst().orElse(null);
            var frozen = snapshots.getJSONObject(i);
            check(asset != null && "READY".equals(asset.status) && work.ownerUsername.equals(asset.createBy)
                            && frozen != null && id.equals(frozen.getString("assetId"))
                            && sha(asset.sha256) && asset.sha256.equals(frozen.getString("sha256"))
                            && Objects.equals(asset.fileSize, frozen.getLong("size"))
                            && Objects.equals(asset.contentType, frozen.getString("contentType")),
                    "原附件已变更或不能安全重试", 409);
        }
    }

    private boolean permits(String intent) {
        if (permitPath == null || !permitPath.isAbsolute() || !Files.isRegularFile(permitPath, LinkOption.NOFOLLOW_LINKS)) { return false; }
        try (var stream = Files.newInputStream(permitPath, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = stream.readNBytes(66);
            return (bytes.length == 64 || bytes.length == 65)
                    && intent.equals(new String(bytes, StandardCharsets.US_ASCII).stripTrailing());
        } catch (IOException | SecurityException error) {
            return false;
        }
    }

    private static boolean sha(String value) { return value != null && value.matches("[a-f0-9]{64}"); }
    private static boolean empty(java.util.List<?> values) { return values != null && values.isEmpty(); }
}
