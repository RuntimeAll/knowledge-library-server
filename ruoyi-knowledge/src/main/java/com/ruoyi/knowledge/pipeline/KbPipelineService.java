package com.ruoyi.knowledge.pipeline;

import com.alibaba.fastjson2.JSON;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.SecurityUtils;
import com.ruoyi.knowledge.importing.mapper.KbImportMapper;
import com.ruoyi.knowledge.review.KbCandidateProxy;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** Business ownership, idempotency and outbound worker fencing; never grants teacher approval. */
@Service
public class KbPipelineService {
    private final KbPipelineStore store;
    private final KbImportMapper imports;
    private final KbCandidateProxy candidates;
    private final String writerName;
    private final String writerId;
    private final String ownerName;
    private final long leaseMillis;
    public KbPipelineService(KbPipelineStore store, KbImportMapper imports, KbCandidateProxy candidates,
            @Value("${knowledge.review.writerUsername:}") String writerName,
            @Value("${knowledge.review.writerUserId:}") String writerId,
            @Value("${knowledge.review.ownerUsername:}") String ownerName,
            @Value("${knowledge.pipeline.leaseSeconds:60}") long leaseSeconds) {
        this.store = store; this.imports = imports; this.candidates = candidates;
        this.writerName = writerName; this.writerId = writerId; this.ownerName = ownerName;
        if (leaseSeconds < 10 || leaseSeconds > 300) { throw new IllegalArgumentException("leaseSeconds must be 10..300"); }
        this.leaseMillis = leaseSeconds * 1000;
    }
    public synchronized PipelineModels.View submit(PipelineModels.Submission request) {
        String owner = SecurityUtils.getUsername();
        check(!owner.equals(writerName), "执行账号不能代替用户提交或批准任务", 403);
        check(KbPipelineStore.hash(request.inputJson()).equals(request.inputSha256()), "输入SHA256不匹配", 409);
        var input = JSON.parseObject(request.inputJson());
        check(input != null && "pipeline-input/v1".equals(input.getString("schemaVersion"))
                && input.getJSONArray("groups") != null && !input.getJSONArray("groups").isEmpty()
                && input.getJSONArray("groups").size() <= 100, "输入格式或题组数量无效", 400);
        String id = "run-" + KbPipelineStore.ownerHash(owner) + "-" + KbPipelineStore.hash(request.submissionKey()).substring(0, 32);
        var previous = store.get(id);
        if (previous != null) {
            owned(previous, owner);
            check(previous.submission.equals(request), "提交键已绑定其他输入", 409); return previous.view();
        }
        check(store.ids(owner).size() < 1000, "任务容量已达上限，保留原账册并归档后扩容", 409);
        var job = new PipelineModels.StoredJob(); job.runId = id; job.ownerUsername = owner;
        job.instanceId = imports.selectInstanceId(); job.submission = request; store.save(job); return job.view();
    }
    public synchronized PipelineModels.Page list(int page, int size) {
        check(page >= 1 && size >= 1 && size <= 100, "分页范围无效", 400);
        String owner = readOwner(); var ids = store.ids(owner);
        // Only filenames are enumerated. Read payloads only for this page.
        var rows = ids.stream().skip((long) (page - 1) * size).limit(size).map(id -> owned(store.get(id), owner).listView()).toList();
        return new PipelineModels.Page(rows, ids.size(), page, size);
    }
    public synchronized PipelineInputEvidence.Image evidence(String id, String artifactId) {
        var job = owned(store.get(id), readOwner());
        check(artifactId != null && artifactId.matches("[A-Za-z0-9_.:-]{1,128}"), "页图身份无效", 400);
        return PipelineInputEvidence.read(job.submission, artifactId);
    }
    public synchronized PipelineModels.View get(String id) { return owned(store.get(id), readOwner()).view(); }
    public synchronized PipelineModels.Assignment claim(PipelineModels.Claim request) {
        writer();
        PipelineModels.StoredJob running = null;
        for (String id : store.ids(ownerName)) {
            var job = owned(store.get(id), ownerName);
            if (!List.of("QUEUED", "RUNNING").contains(job.state)) { continue; }
            // Sticky worker: expiry never authorizes another host to steal an unknown model process.
            if (job.workerId != null && !job.workerId.equals(request.workerId())) { continue; }
            if (job.state.equals("QUEUED")) { return assign(job, request.workerId()); }
            if (running == null) { running = job; }
        }
        return running == null ? null : assign(running, request.workerId());
    }
    private PipelineModels.Assignment assign(PipelineModels.StoredJob job, String workerId) {
        job.workerId = workerId;
        if (job.leaseToken == null) { job.leaseToken = UUID.randomUUID().toString(); }
        job.state = "RUNNING"; job.leaseUntil = System.currentTimeMillis() + leaseMillis;
        store.save(job);
        return new PipelineModels.Assignment(job.view(), job.submission,
                new PipelineModels.Lease(job.workerId, job.leaseToken, job.epoch));
    }
    public synchronized PipelineModels.View heartbeat(String id, PipelineModels.Lease lease) {
        writer(); var job = owned(store.get(id), ownerName); token(job, lease);
        if (job.state.equals("RUNNING")) { job.leaseUntil = System.currentTimeMillis() + leaseMillis; store.save(job); }
        return job.view();
    }
    public synchronized PipelineModels.View progress(String id, PipelineModels.Progress progress) {
        writer(); var job = writable(id, progress.lease());
        check(KbPipelineStore.hash(progress.viewJson()).equals(progress.sha256()), "状态快照哈希不匹配", 409);
        var view = JSON.parseObject(progress.viewJson());
        check(view != null && id.equals(view.getString("runId")) && job.ownerUsername.equals(view.getString("ownerUsername"))
                && job.instanceId.equals(view.getString("instanceId")), "状态快照身份不匹配", 409);
        String state = view.getString("status");
        check(List.of("ACTIVE", "WAITING_APPROVAL", "WAITING_GRANULARITY_EXCEPTION", "WAITING_RENDER", "NEEDS_REVIEW",
                "NEEDS_VISUAL_REVIEW", "COMPLETE", "PAUSED", "CANCELLED").contains(state), "执行状态无效", 400);
        if (!Objects.equals(job.progressJson, progress.viewJson())) {
            job.progressJson = progress.viewJson();
            if (state.equals("COMPLETE")) { job.state = "COMPLETE"; job.version++; }
            store.save(job);
        }
        return job.view();
    }
    public synchronized PipelineModels.View control(String id, PipelineModels.Control command) {
        String owner = SecurityUtils.getUsername(); check(!owner.equals(writerName), "执行账号无用户控制权限", 403);
        var job = owned(store.get(id), owner); String hash = KbPipelineStore.hash(JSON.toJSONString(command));
        var old = job.controls.stream().filter(x -> x.requestId().equals(command.requestId())).findFirst();
        if (old.isPresent()) { check(old.get().hash().equals(hash), "控制键已绑定其他动作", 409); return job.view(); }
        check(job.version == command.expectedVersion(), "任务版本已变化", 409);
        check(!List.of("CANCELLED", "COMPLETE").contains(job.state), "终态任务不能继续控制", 409);
        check(job.controls.size() < 1000, "控制记录容量已达上限", 409);
        job.state = switch (command.action()) { case "PAUSE" -> "PAUSED"; case "CANCEL" -> "CANCELLED";
            case "CONTINUE" -> job.workerId == null ? "QUEUED" : "RUNNING"; default -> throw new ServiceException("控制动作无效", 400); };
        // Epoch changes on every user control; old progress/candidates cannot cross this fence.
        job.epoch++; job.version++; job.leaseUntil = 0;
        job.controls.add(new PipelineModels.ControlReceipt(command.requestId(), hash)); store.save(job); return job.view();
    }
    public synchronized PipelineModels.View upload(String id, PipelineModels.CandidateUpload upload) {
        writer(); var job = writable(id, upload.lease()); var value = upload.candidate();
        check(value != null && "CODEX".equals(value.workerKind()) && Boolean.TRUE.equals(value.current())
                && job.ownerUsername.equals(value.ownerUsername()) && job.instanceId.equals(value.instanceId()), "候选不是当前可信执行结果", 409);
        candidates.validateUploaded(value, id);
        check(value.candidateRevision() != null && value.candidateRevision() > 0 && value.groupKey() != null
                && List.of("ORIGINAL", "VARIANT_1", "VARIANT_2", "EXTENSION").contains(value.role()), "候选版本或角色无效", 400);
        var previous = job.candidates.stream().filter(x -> x.groupKey().equals(value.groupKey()) && x.role().equals(value.role()))
                .max(java.util.Comparator.comparingInt(PipelineModels.CandidatePointer::revision));
        if (previous.isPresent()) {
            var old = previous.get();
            check(value.candidateRevision() > old.revision() || value.candidateRevision() == old.revision()
                    && value.candidateHash().equals(old.candidateHash()) && value.candidateKey().equals(old.candidateKey()), "候选修订已过期或冲突", 409);
        }
        check(job.candidates.size() < 2000 || job.candidates.stream().anyMatch(x -> x.candidateKey().equals(value.candidateKey())), "候选记录容量已达上限", 409);
        store.candidate(id, value);
        job.candidates.removeIf(x -> x.candidateKey().equals(value.candidateKey()));
        job.candidates.add(new PipelineModels.CandidatePointer(value.candidateKey(), value.groupKey(), value.role(), value.candidateRevision(), value.candidateHash(), job.epoch));
        store.save(job); return job.view();
    }
    private PipelineModels.StoredJob writable(String id, PipelineModels.Lease lease) {
        var job = owned(store.get(id), ownerName); token(job, lease);
        check(job.state.equals("RUNNING") && lease.epoch() == job.epoch && job.leaseUntil > System.currentTimeMillis(), "任务租期或控制代次已失效", 409);
        return job;
    }
    private void token(PipelineModels.StoredJob job, PipelineModels.Lease lease) {
        check(lease != null && Objects.equals(job.workerId, lease.workerId()) && job.leaseToken != null
                && java.security.MessageDigest.isEqual(job.leaseToken.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                    lease.leaseToken().getBytes(java.nio.charset.StandardCharsets.UTF_8)), "执行器租约身份不匹配", 403);
    }
    private PipelineModels.StoredJob owned(PipelineModels.StoredJob job, String owner) {
        check(job != null, "任务不存在", 404);
        check(owner.equals(job.ownerUsername) && Objects.equals(imports.selectInstanceId(), job.instanceId), "任务归属或知识库实例不匹配", 403);
        return job;
    }
    private String readOwner() { if (SecurityUtils.getUsername().equals(writerName)) { writer(); return ownerName; } return SecurityUtils.getUsername(); }
    private void writer() {
        check(!writerName.isBlank() && !writerId.isBlank() && !ownerName.isBlank()
                && SecurityUtils.getUsername().equals(writerName) && SecurityUtils.getUserId().toString().equals(writerId), "仅允许配置的专用执行账号", 403);
    }
    private static void check(boolean valid, String message, int code) { if (!valid) { throw new ServiceException(message, code); } }
}
