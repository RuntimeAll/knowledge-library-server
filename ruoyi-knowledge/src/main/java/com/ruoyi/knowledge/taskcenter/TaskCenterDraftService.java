package com.ruoyi.knowledge.taskcenter;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.knowledge.taskcenter.mapper.TaskCenterMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.array;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.canonical;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.check;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.hash;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.hashText;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.id;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.key;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.number;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.object;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.read;

/** Draft conversation is not a submitted task. Every new user turn fences stale Mac proposals. */
@Service
@ConditionalOnProperty(prefix="knowledge.task-center", name="enabled", havingValue="true")
public class TaskCenterDraftService {
    private final TaskCenterMapper mapper;
    private final TaskCenterAccess access;
    private final TaskCenterValidation validation;
    private final TaskCenterExecutionService execution;
    private final long leaseMillis;
    private TaskCenterProductReference references;

    @org.springframework.beans.factory.annotation.Autowired
    void productReferences(TaskCenterProductReference service) { references = service; }
    private final org.springframework.transaction.support.TransactionTemplate transactions;
    public TaskCenterDraftService(TaskCenterMapper mapper, TaskCenterAccess access, TaskCenterValidation validation,
            TaskCenterExecutionService execution, @Value("${knowledge.task-center.lease-seconds:120}") long seconds, org.springframework.transaction.PlatformTransactionManager manager) {
        this.mapper = mapper; this.access = access; this.validation = validation; this.execution = execution; this.leaseMillis = seconds * 1000; this.transactions = new org.springframework.transaction.support.TransactionTemplate(manager);
    }
    public TaskCenterModels.DraftView create(TaskCenterModels.DraftCreate request) {
        try { return transactions.execute(status -> accept(request)); }
        catch (org.springframework.dao.DuplicateKeyException ex) {
            var previous = mapper.draftKey(access.ownerId(), key(request.operationKey())); if (previous == null) { throw ex; }
            check(hash(TaskCenterTaskService.safe(request)).equals(previous.createRequestHash), "草稿创建键已用于其他内容", 409); return read(previous.createReceiptJson, TaskCenterModels.DraftView.class);
        }
    }
    private TaskCenterModels.DraftView accept(TaskCenterModels.DraftCreate request) {
        String owner = access.ownerId(); key(request.operationKey()); String hash = hash(TaskCenterTaskService.safe(request));
        var previous = mapper.draftKey(owner, request.operationKey());
        if (previous != null) { check(hash.equals(previous.createRequestHash), "草稿创建键已用于其他内容", 409); return read(previous.createReceiptJson, TaskCenterModels.DraftView.class); }
        validateMessage(request.message(), request.assetRefs(), false);
        check(request.originResult() == null || request.referenceProduct() != null, "制作来源需要准确成品版本", 400);
        var draft = new TaskCenterRows.Draft(); draft.id = id(); draft.ownerUserId = owner; draft.state = "EDITING";
        draft.rowVersion = 1; draft.draftRevision = 1; draft.epoch = 1; draft.createdAt = System.currentTimeMillis(); draft.updatedAt = draft.createdAt;
        draft.createOperationKey = request.operationKey(); draft.createRequestHash = hash;
        var entries = new JSONArray();
        if (request.referenceProduct() != null) {
            var snapshot = references.snapshot(request.referenceProduct(), request.originResult(), owner);
            entries.add(TaskCenterProductReference.contextRecord("SET", draft.draftRevision, snapshot));
        }
        if (request.message() != null && !request.message().isBlank()) { entries.add(message("user", request.message(), request.assetRefs())); }
        draft.messagesJson = canonical(entries); var view = view(draft); draft.createReceiptJson = canonical(view); mapper.insertDraft(draft); return view;
    }
    public TaskCenterModels.DraftView createOperation(String key) {
        var row = mapper.draftKey(access.ownerId(), TaskCenterJson.key(key)); check(row != null, "草稿创建记录不存在", 404);
        return read(row.createReceiptJson, TaskCenterModels.DraftView.class);
    }
    public TaskCenterModels.DraftView get(String id) { var row = mapper.draft(id); access.own(row); return view(row); }
    @Transactional(readOnly = true)
    public TaskCenterModels.DraftView messageOperation(String id, String operationKey) {
        var draft = mapper.draft(id);
        access.own(draft);
        var operation = findOperation(draft, "USER", operationKey);
        var receipt = operation == null ? null : operation.getObject("receipt", TaskCenterModels.DraftView.class);
        // A close operation is also a USER record; only return saved-turn receipts here.
        check(receipt != null && "PENDING_TRIAGE".equals(receipt.state()), "未找到本次草稿消息回执", 404);
        return receipt;
    }

    @Transactional
    public TaskCenterModels.DraftView message(String id, TaskCenterModels.DraftMessage request) {
        var draft = mapper.lockDraft(id); access.own(draft); var previous = repeated(draft, "USER", request.operationKey(), request);
        if (previous != null) { return previous; }
        check(draft.draftRevision == request.expectedDraftRevision() && !"CLOSED".equals(draft.state), "草稿已变化或关闭", 409);
        var update = request.referenceProductUpdate();
        if (request.expectedRowVersion() != null || update != null) {
            check(draft.rowVersion == number(request.expectedRowVersion()), "草稿已变化，请刷新", 409);
        }
        boolean hasText = request.message() != null && !request.message().isBlank();
        var hasAssets = request.assetRefs() != null && !request.assetRefs().isEmpty();
        check(hasText || hasAssets || update != null, "请输入要求、上传资料或修改参考", 400);
        validateMessage(request.message(), request.assetRefs(), false);
        var entries = array(draft.messagesJson);
        if (update != null) {
            check("SET".equals(update.action()) || "CLEAR".equals(update.action()), "成品参考操作无效", 400);
            check("SET".equals(update.action()) ? update.referenceProduct() != null
                    : update.referenceProduct() == null && update.originResult() == null, "成品参考操作与版本不符", 400);
            var snapshot = update.referenceProduct() == null ? null : references.snapshot(update.referenceProduct(), update.originResult(), access.ownerId());
            entries.add(TaskCenterProductReference.contextRecord(update.action(), draft.draftRevision + 1, snapshot));
        }
        if (draft.proposalJson != null) { entries.add(JSONObject.of("kind", "PROPOSAL_HISTORY", "draftRevision", draft.draftRevision, "proposal", object(draft.proposalJson), "proposalHash", draft.proposalHash)); }
        if (hasText || hasAssets) { entries.add(message("user", request.message(), request.assetRefs())); }
        draft.messagesJson = canonical(entries);
        draft.draftRevision++; draft.rowVersion++; draft.epoch++; draft.lastSequence = 0; draft.state = "PENDING_TRIAGE";
        draft.proposalJson = null; draft.proposalHash = null; draft.diagnosticJson = null; draft.executorId = null; draft.leaseTokenHash = null; draft.leaseUntil = 0;
        draft.requestKey = id(); draft.requestHash = TaskCenterProductReference.current(draft) == null
                ? hash(messages(draft)) : hash(JSONObject.of("messages", messages(draft), "referenceProduct", TaskCenterProductReference.current(draft))); draft.updatedAt = System.currentTimeMillis();
        return save(draft, "USER", request.operationKey(), request);
    }
    @Transactional
    public TaskCenterModels.DraftView close(String id, TaskCenterModels.DraftClose request) {
        var draft = mapper.lockDraft(id); access.own(draft); var previous = repeated(draft, "USER", request.operationKey(), request);
        if (previous != null) { return previous; }
        check(draft.draftRevision == request.expectedDraftRevision() && !"CLOSED".equals(draft.state), "草稿已变化或关闭", 409);
        draft.state = "CLOSED"; draft.epoch++; draft.rowVersion++; draft.leaseUntil = 0; draft.updatedAt = System.currentTimeMillis(); return save(draft, "USER", request.operationKey(), request);
    }
    @Transactional
    public TaskCenterModels.Assignment heartbeat(String id, TaskCenterModels.LeaseRequest request, boolean recover) {
        var draft = mapper.lockDraft(id); lease(draft, request.lease(), request.draftRevision(), recover);
        draft.leaseUntil = System.currentTimeMillis() + leaseMillis; draft.updatedAt = System.currentTimeMillis(); mapper.updateDraft(draft);
        return execution.draftAssignment(draft, request.lease().leaseToken());
    }
    @Transactional
    public TaskCenterModels.DraftView resolve(String id, TaskCenterModels.DraftResolution request) {
        access.worker(request.lease().executorId()); var draft = mapper.lockDraft(id); check(draft != null, "草稿不存在", 404);
        var previous = repeated(draft, "EXECUTOR:" + request.lease().executorId(), request.eventKey(), request);
        if (previous != null) { return previous; }
        lease(draft, request.lease(), request.draftRevision(), false);
        check(Objects.equals(draft.requestHash, request.requestHash()) && number(request.sequence()) == draft.lastSequence + 1, "草稿请求或事件序号不符", 409);
        check(request.resolutionKind() != null && List.of("SKILL", "ADHOC", "QUESTION", "ERROR").contains(request.resolutionKind()), "草稿分诊类型无效", 400);
        if (List.of("SKILL", "ADHOC").contains(request.resolutionKind())) {
            check(request.proposal() != null, "缺少完整任务建议", 400); var spec = TaskCenterModels.Spec.fromJson(request.proposal()); validation.proposal(spec, access.workerOwner());
            check(("SKILL".equals(request.resolutionKind()) ? "skill" : "adhoc").equals(spec.type()), "分诊类型与建议不符", 400);
            draft.proposalJson = canonical(request.proposal()); draft.proposalHash = hash(request.proposal()); draft.state = "PROPOSED";
        } else {
            check("ERROR".equals(request.resolutionKind()) || request.question() != null && !request.question().isBlank(), "追问不能为空", 400);
            draft.state = "EDITING"; draft.proposalJson = null; draft.proposalHash = null;
        }
        var entries = array(draft.messagesJson);
        if (request.question() != null && !request.question().isBlank()) { entries.add(message("assistant", request.question(), null)); }
        draft.messagesJson = canonical(entries); draft.diagnosticJson = canonical(request.diagnostic()); draft.lastSequence = number(request.sequence());
        draft.rowVersion++; draft.leaseUntil = 0; draft.updatedAt = System.currentTimeMillis();
        return save(draft, "EXECUTOR:" + request.lease().executorId(), request.eventKey(), request);
    }
    private void lease(TaskCenterRows.Draft draft, TaskCenterModels.Lease lease, Integer revision, boolean recover) {
        check(draft != null, "草稿不存在", 404); check(lease != null, "缺少草稿租约", 400); access.worker(lease.executorId());
        check("TRIAGING".equals(draft.state) && revision != null && draft.draftRevision == revision
                && draft.epoch == number(lease.epoch()) && Objects.equals(draft.executorId, lease.executorId())
                && equal(draft.leaseTokenHash, hashText(lease.leaseToken())), "草稿代次或租约已失效", 409);
        check(recover || draft.leaseUntil > System.currentTimeMillis(), "草稿租约过期，请显式恢复", 410);
    }
    private TaskCenterModels.DraftView repeated(TaskCenterRows.Draft draft, String actor, String key, Object request) {
        var entry = findOperation(draft, actor, key);
        if (entry == null) { return null; }
        check(hash(TaskCenterTaskService.safe(request)).equals(entry.getString("requestHash")), "草稿操作键已绑定不同内容", 409);
        return entry.getObject("receipt", TaskCenterModels.DraftView.class);
    }
    private JSONObject findOperation(TaskCenterRows.Draft draft, String actor, String key) {
        TaskCenterJson.key(key);
        return array(draft.messagesJson).toJavaList(JSONObject.class).stream()
                .filter(entry -> "OPERATION".equals(entry.getString("kind")) && actor.equals(entry.getString("actor"))
                        && key.equals(entry.getString("key")))
                .findFirst().orElse(null);
    }
    private TaskCenterModels.DraftView save(TaskCenterRows.Draft draft, String actor, String key, Object request) {
        var view = view(draft); var entries = array(draft.messagesJson);
        entries.add(JSONObject.of("kind", "OPERATION", "actor", actor, "key", key, "requestHash", hash(TaskCenterTaskService.safe(request)), "receipt", view));
        draft.messagesJson = canonical(entries); mapper.updateDraft(draft); return view;
    }
    static TaskCenterModels.DraftView view(TaskCenterRows.Draft row) {
        var recovered = TaskCenterWithdrawal.context(row);
        return new TaskCenterModels.DraftView(row.id, row.state, String.valueOf(row.rowVersion), row.draftRevision,
                messages(row), object(row.proposalJson), row.proposalHash, object(row.diagnosticJson), row.submittedTaskId,
                recovered == null ? null : recovered.getJSONObject("editableSpec"), TaskCenterProductReference.current(row));
    }
    static List<JSONObject> messages(TaskCenterRows.Draft row) {
        return array(row.messagesJson).toJavaList(JSONObject.class).stream().filter(x -> "MESSAGE".equals(x.getString("kind"))).toList();
    }
    private JSONObject message(String role, String text, List<String> assets) {
        return JSONObject.of("kind", "MESSAGE", "messageId", id(), "role", role, "content", text, "assetRefs", assets == null ? List.of() : assets, "createdAt", System.currentTimeMillis());
    }
    private void validateMessage(String message, List<String> assets, boolean required) {
        check(!required || message != null && !message.isBlank(), "消息不能为空", 400); check(message == null || message.length() <= 4000, "消息过长", 400);
        if (assets == null || assets.isEmpty()) { return; } check(assets.size() <= 100, "附件过多", 400);
        var rows = mapper.assets(assets.stream().map(TaskCenterJson::number).toList());
        check(rows.size() == assets.stream().distinct().count() && rows.stream().allMatch(a -> "READY".equals(a.status) && access.username().equals(a.createBy)), "附件不存在或不属于本人", 403);
    }
    private boolean equal(String a, String b) { return a != null && b != null && MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8)); }
}
