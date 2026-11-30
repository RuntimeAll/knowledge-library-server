package com.ruoyi.knowledge.clienttask;

import com.ruoyi.knowledge.clienttask.mapper.ClientTaskMapper;

import com.ruoyi.common.utils.SecurityUtils;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.ruoyi.knowledge.clienttask.ClientTaskSupport.check;
import static com.ruoyi.knowledge.clienttask.ClientTaskSupport.id;
import static com.ruoyi.knowledge.clienttask.ClientTaskSupport.hash;
import static com.ruoyi.knowledge.clienttask.ClientTaskSupport.canonical;
import static com.ruoyi.knowledge.clienttask.ClientTaskSupport.config;
import static com.ruoyi.knowledge.clienttask.ClientTaskSupport.object;

/** SQL is the execution authority. Leases never appear in phone task views. */
@Service
public class ClientTaskExecutionService {
    private final ClientTaskMapper mapper;
    private final ClientTaskResultService results;
    private final String workerUsername, ownerUsername, leaseSecret;
    private final long leaseMillis;
    public ClientTaskExecutionService(ClientTaskMapper mapper, ClientTaskResultService results,
            @Value("${knowledge.client.workerUsername:${knowledge.review.writerUsername:}}") String worker,
            @Value("${knowledge.client.ownerUsername:${knowledge.review.ownerUsername:}}") String owner,
            @Value("${knowledge.client.leaseSeconds:120}") long leaseSeconds,
            @Value("${knowledge.client.leaseSecret:${token.secret}}") String leaseSecret) {
        this.mapper = mapper; this.results = results; this.workerUsername = worker; this.ownerUsername = owner;
        check(leaseSecret != null && leaseSecret.length() >= 16, "执行租约密钥配置无效", 400); this.leaseSecret = leaseSecret;
        check(leaseSeconds >= 10 && leaseSeconds <= 600, "任务租期配置无效", 400); this.leaseMillis = leaseSeconds * 1000;
    }
    @Transactional
    public ClientTaskModels.Assignment claim(ClientTaskModels.Claim request) {
        worker();
        check(request != null && request.executorId() != null && request.executorId().matches("[A-Za-z0-9_.:-]{1,128}"), "执行端身份无效", 400);
        check(request.modes() != null && !request.modes().isEmpty() && request.modes().size() <= 4
                && request.modes().stream().allMatch(List.of("PRACTICE", "VARIANT", "INTAKE", "ERROR_COLLECTION")::contains), "执行能力无效", 400);
        var previous = mapper.running(ownerUsername, request.executorId(), request.modes());
        if (previous != null) { return repeatClaim(previous.id, request.executorId()); }
        for (int attempt = 0; attempt < 4; attempt++) {
            var execution = mapper.queued(ownerUsername, request.modes());
            if (execution == null) { return null; }
            var work = mapper.lockWork(execution.workOrderId);
            if (!work.currentExecutionId.equals(execution.id)) { continue; }
            String token = leaseToken(execution, request.executorId()); long now = System.currentTimeMillis();
            if (mapper.claim(execution.id, request.executorId(), hash(token), now + leaseMillis, now) == 0) { continue; }
            mapper.applyWork(work.id, execution.id, "RUNNING", "执行端已领取，处理中", now);
            return assignment(mapper.execution(execution.id), new ClientTaskModels.Lease(request.executorId(), execution.epoch, token));
        }
        return null;
    }
    private ClientTaskModels.Assignment repeatClaim(String id, String executor) {
        var execution = locked(id);
        check(execution.state.equals("RUNNING") && executor.equals(execution.executorId), "原领取状态已变化，请对账", 409);
        check(execution.leaseUntil > System.currentTimeMillis(), "原租约已过期，须用已保存租约显式恢复", 410);
        String token = leaseToken(execution, executor);
        check(hash(token).equals(execution.leaseTokenHash), "历史租约请用已保存信息恢复", 409);
        return assignment(execution, new ClientTaskModels.Lease(executor, execution.epoch, token));
    }
    private String leaseToken(ClientTaskRows.Execution execution, String executor) {
        try {
            var mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(leaseSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            String message = "knowledge-client-execution-lease/v1\n" + execution.id + "\n" + execution.epoch + "\n" + executor;
            return java.util.HexFormat.of().formatHex(mac.doFinal(message.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.GeneralSecurityException ex) { throw new IllegalStateException("执行租约签发失败", ex); }
    }
    @Transactional
    public ClientTaskModels.Assignment heartbeat(String id, ClientTaskModels.Lease lease) {
        worker(); var execution = locked(id); validateLease(execution, lease, false);
        long now = System.currentTimeMillis(); mapper.heartbeat(id, now + leaseMillis, now);
        execution.leaseUntil = now + leaseMillis; return assignment(execution, lease);
    }
    @Transactional
    public ClientTaskModels.Assignment recover(String id, ClientTaskModels.Lease lease) {
        worker(); var execution = locked(id); validateLease(execution, lease, true);
        long now = System.currentTimeMillis(); mapper.heartbeat(id, now + leaseMillis, now);
        execution.leaseUntil = now + leaseMillis; return assignment(execution, lease);
    }
    @com.ruoyi.knowledge.review.KbQualityWrite(dependency="NONE")
    @Transactional
    public ClientTaskModels.EventReceipt event(String id, ClientTaskModels.Event request) {
        worker(); check(request != null && request.lease() != null, "缺少执行租约", 400);
        var execution = locked(id);
        identity(execution, request.lease());
        var safePayload = object(canonical(request)); safePayload.getJSONObject("lease").remove("leaseToken");
        String payload = canonical(safePayload), payloadHash = hash(payload);
        var old = mapper.event(id, request.lease().epoch(), request.eventKey());
        if (old != null) {
            check(Objects.equals(old.payloadHash, payloadHash), "回传键已绑定不同内容", 409);
            return new ClientTaskModels.EventReceipt(id, old.eventKey, "DUPLICATE", execution.lastSequence, execution.state, old.resultId);
        }
        validateLease(execution, request.lease(), false);
        check(request.sequence() == execution.lastSequence + 1, "回传序号不连续，请按原序重放", 409);
        check(mapper.eventBySequence(id, execution.epoch, request.sequence()) == null, "序号已被其他事件使用", 409);
        check(List.of("PROGRESS", "WAITING_INPUT", "FAILED", "COMPLETED").contains(request.type()), "回传类型无效", 400);
        var work = mapper.work(execution.workOrderId);
        String resultId = request.type().equals("COMPLETED") ? results.save(work, execution, request.result(), workerUsername) : null;
        check(request.type().equals("COMPLETED") || request.result() == null, "非完成事件不能携带结果", 400);
        String state = switch (request.type()) { case "PROGRESS" -> "RUNNING"; case "COMPLETED" -> "COMPLETED"; default -> request.type(); };
        long now = System.currentTimeMillis();
        var row = new ClientTaskRows.EventRow(); row.id = id(); row.executionId = id; row.epoch = execution.epoch;
        row.eventKey = request.eventKey(); row.sequence = request.sequence(); row.payloadHash = payloadHash;
        row.payloadJson = payload; row.decision = "APPLIED"; row.resultId = resultId; row.receivedAt = now;
        mapper.insertEvent(row); mapper.applyExecution(id, state, request.sequence(), now);
        mapper.applyWork(work.id, id, state, safeMessage(request.message()), now);
        return new ClientTaskModels.EventReceipt(id, request.eventKey(), "APPLIED", request.sequence(), state, resultId);
    }
    private ClientTaskRows.Execution locked(String id) {
        var initial = mapper.execution(id); check(initial != null, "执行任务不存在", 404);
        var work = mapper.lockWork(initial.workOrderId);
        check(ownerUsername.equals(work.ownerUsername), "执行任务不在绑定范围", 403);
        var submission = mapper.submission(initial.submissionId);
        check(submission == null || !object(submission.configJson).containsKey("taskType"), "新协议执行必须使用任务中心租约与结果接口", 409);
        return mapper.lockExecution(id);
    }
    private void validateLease(ClientTaskRows.Execution execution, ClientTaskModels.Lease lease, boolean allowExpired) {
        identity(execution, lease);
        check(execution.epoch == lease.epoch() && execution.state.equals("RUNNING"), "执行代次已失效或已终结", 410);
        check(mapper.work(execution.workOrderId).currentExecutionId.equals(execution.id), "此输入已被新修订替代", 410);
        check(allowExpired || execution.leaseUntil > System.currentTimeMillis(), "租约已到期，须由原执行端显式恢复", 410);
    }
    private void identity(ClientTaskRows.Execution execution, ClientTaskModels.Lease lease) {
        check(lease != null && lease.leaseToken() != null && execution.executorId != null && execution.executorId.equals(lease.executorId())
                && execution.leaseTokenHash != null && MessageDigest.isEqual(execution.leaseTokenHash.getBytes(StandardCharsets.UTF_8),
                hash(lease.leaseToken()).getBytes(StandardCharsets.UTF_8)), "执行端租约身份不匹配", 403);
    }
    private ClientTaskModels.Assignment assignment(ClientTaskRows.Execution execution, ClientTaskModels.Lease lease) {
        var submission = mapper.submission(execution.submissionId);
        return new ClientTaskModels.Assignment(execution.id, execution.workOrderId, submission.id,
                submission.revision, submission.inputHash, config(submission.configJson), lease, execution.leaseUntil, execution.lastSequence + 1);
    }
    private void worker() { check(!workerUsername.isBlank() && !ownerUsername.isBlank()
            && workerUsername.equals(SecurityUtils.getUsername()), "当前账号不是已绑定的任务执行身份", 403); }
    private static String safeMessage(String value) { return value == null ? "" : value.substring(0, Math.min(1000, value.length())); }
}
