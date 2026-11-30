package com.ruoyi.knowledge.taskcenter;

import com.ruoyi.common.utils.SecurityUtils;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.check;

/** Binds the existing trusted worker account to an explicit owner, never browser-selected ownership. */
@Component
@ConditionalOnProperty(prefix="knowledge.task-center", name="enabled", havingValue="true")
public class TaskCenterAccess {
    private final String workerUsername;
    private final String ownerUsername;
    private final String executorId;
    private final TaskCenterOnlineAcceptance onlineAcceptance;

    TaskCenterAccess(String worker, String owner, String executor) {
        this(worker, owner, executor, "", "", "");
    }

    @Autowired
    public TaskCenterAccess(@Value("${knowledge.task-center.worker-username:}") String worker,
            @Value("${knowledge.task-center.owner-username:}") String owner,
            @Value("${knowledge.task-center.executor-id:mac-local}") String executor,
            @Value("${knowledge.task-center.online-acceptance-owner-id:}") String acceptanceOwnerId,
            @Value("${knowledge.task-center.online-acceptance-run-id:}") String acceptanceRunId,
            @Value("${knowledge.task-center.online-acceptance-allowlist:}") String acceptanceAllowlist) {
        this.workerUsername = worker; this.ownerUsername = owner; this.executorId = executor;
        this.onlineAcceptance = new TaskCenterOnlineAcceptance(acceptanceOwnerId, acceptanceRunId, acceptanceAllowlist);
    }
    public String ownerId() { owner(); return String.valueOf(SecurityUtils.getUserId()); }
    public String username() { return SecurityUtils.getUsername(); }
    public void owner() { check(!workerUsername.equals(username()), "执行端不能执行用户确认操作", 403); }
    public void own(TaskCenterRows.Work row) { check(row != null, "任务不存在", 404); check(ownerId().equals(row.ownerUserId), "无权访问任务", 403); }
    public void own(TaskCenterRows.Draft row) { check(row != null, "草稿不存在", 404); check(ownerId().equals(row.ownerUserId), "无权访问草稿", 403); }
    public void worker(String executor) {
        check(!workerUsername.isBlank() && workerUsername.equals(username()), "不是已配置执行账号", 403);
        check(executorId.equals(executor), "执行端身份未获授权", 403);
        check(!ownerUsername.isBlank(), "执行端未绑定用户", 403);
    }
    public String workerOwner() { return ownerUsername; }
    String onlineAcceptanceRun(String taskId, String submissionId) {
        if (workerUsername.isBlank() || !workerUsername.equals(username())
                || TaskCenterOnlineAcceptance.OWNER.equals(workerUsername)
                || TaskCenterOnlineAcceptance.OWNER.equals(ownerUsername) || isDedicatedDevelopmentBinding()) {
            return null;
        }
        return onlineAcceptance.approvedRun(taskId, submissionId);
    }

    boolean ownsOnlineAcceptance(TaskCenterRows.Work work) { return onlineAcceptance.owns(work); }

    static boolean permitsWorkerExecution(TaskCenterAccess access, TaskCenterRows.Work work, TaskCenterRows.Execution execution) {
        if (work == null || execution == null || !Objects.equals(work.id, execution.workOrderId)
                || !"task-center/v1".equals(work.protocolVersion)) { return false; }
        return Objects.equals(access.workerOwner(), work.ownerUsername)
                || (access.ownsOnlineAcceptance(work) && access.onlineAcceptanceRun(work.id, execution.submissionId) != null);
    }

    boolean isDedicatedDevelopmentBinding() {
        return "admin-test".equals(ownerUsername) && "admin-test-2".equals(workerUsername)
                && "knowledge-development-v1".equals(executorId);
    }
}
