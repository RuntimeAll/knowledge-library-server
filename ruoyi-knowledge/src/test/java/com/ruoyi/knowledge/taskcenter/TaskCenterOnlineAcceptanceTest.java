package com.ruoyi.knowledge.taskcenter;

import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.common.core.domain.entity.SysUser;
import com.ruoyi.common.core.domain.model.LoginUser;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.taskcenter.mapper.TaskCenterMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TaskCenterOnlineAcceptanceTest {
    private static final String TASK = "12345678-aaaa-bbbb-cccc-123456789012";
    private static final String SUBMISSION = "12345678-aaaa-bbbb-cccc-123456789013";
    private static final String NEXT = "12345678-aaaa-bbbb-cccc-123456789014";
    private static final String RUN = "prd102-acceptance-test";
    private static final String FORMAL_OWNER = "formal-owner";
    private static final String WORKER = "formal-worker";
    private static final String EXECUTOR = "formal-mac";
    private static final String DIGEST = "a".repeat(64);
    private static final List<TaskCenterModels.Capability> CAPABILITIES =
            List.of(new TaskCenterModels.Capability("practice", "1", List.of("PRACTICE")));
    private static final List<TaskCenterModels.ProductionCapability> PRODUCTION =
            List.of(new TaskCenterModels.ProductionCapability("practice-g4", "1", DIGEST, DIGEST, DIGEST));

    @TempDir Path temp;
    private Path allowlist;
    private TaskCenterAccess access;
    private final TaskCenterMapper mapper = mock(TaskCenterMapper.class);
    private final TaskCenterTaskService tasks = mock(TaskCenterTaskService.class);
    private TaskCenterExecutionService execution;

    @BeforeEach
    void configureBinding() throws Exception {
        allowlist = temp.resolve("acceptance-pairs.txt");
        Files.writeString(allowlist, "runId=" + RUN + "\n" + TASK + "/" + SUBMISSION + "\n");
        access = new TaskCenterAccess(WORKER, FORMAL_OWNER, EXECUTOR, "130", RUN, allowlist.toString());
        execution = new TaskCenterExecutionService(mapper, access, tasks, null, null, null,
                mock(TaskCenterInputService.class), "isolated-unit-test-lease-secret", 120, "");
        login(99, WORKER);
    }

    @AfterEach
    void clearLogin() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void ordinaryClaimsKeepExistingOwnerAndExactRequestsMustBeRegistered() {
        when(mapper.pendingExecutions(FORMAL_OWNER, CAPABILITIES, PRODUCTION, true, null, null)).thenReturn(List.of());
        assertNull(execution.claim(claim(null, null)));
        verify(mapper).pendingExecutions(FORMAL_OWNER, CAPABILITIES, PRODUCTION, true, null, null);
        clearInvocations(mapper);
        assertEquals(403, assertThrows(ServiceException.class, () -> execution.claim(claim(TASK, NEXT))).getCode());
        verifyNoInteractions(mapper);
        login(131, "admin-test-2");
        assertEquals(403, assertThrows(ServiceException.class, () -> execution.claim(claim(TASK, SUBMISSION))).getCode());
        verifyNoInteractions(mapper);
    }

    @Test
    void exactClaimRechecksNumericOwnerBeforeWritingLease() {
        var row = queued();
        row.ownerUserId = "131";
        assertEquals(403, assertThrows(ServiceException.class, () -> execution.claim(claim(TASK, SUBMISSION))).getCode());
        verify(mapper, never()).updateExecution(any());
        verifyNoInteractions(tasks);
    }

    @Test
    void exactClaimWritesAcceptanceRunAndCannotReadAnotherSubmission() throws Exception {
        var work = queued();
        var assigned = execution.claim(claim(TASK, SUBMISSION));
        assertNotNull(assigned);
        assertEquals(SUBMISSION, ((TaskCenterModels.TaskPayload) assigned.payload()).submissionId());
        var detail = ArgumentCaptor.forClass(JSONObject.class);
        verify(tasks).record(eq(work), eq("CLAIMED"), eq("EXECUTOR"), eq(EXECUTOR), anyString(),
                anyString(), detail.capture(), isNull(), eq("PENDING"));
        assertEquals(RUN, detail.getValue().getString("acceptanceRunId"));
        var original = mapper.execution("execution");
        assertTrue(TaskCenterAccess.permitsWorkerExecution(access, work, original));
        original.submissionId = NEXT;
        assertFalse(TaskCenterAccess.permitsWorkerExecution(access, work, original));
        original.submissionId = SUBMISSION;
        Files.writeString(allowlist, "runId=" + RUN + "\n");
        assertFalse(TaskCenterAccess.permitsWorkerExecution(access, work, original));
        assertEquals(403, assertThrows(ServiceException.class, () -> execution.event("execution", "event-key")).getCode());
        verify(mapper, never()).eventByKey(anyString(), anyString());
    }

    @Test
    void teachingArchiveRequiresCurrentLeaseAndExactResolvedSnapshot() throws Exception {
        var work = queued();
        var assigned = execution.claim(claim(TASK, SUBMISSION));
        work.lifecycleState = "RUNNING";
        var row = mapper.execution("execution");
        row.inputHash = DIGEST;
        row.resolvedInputHash = "b".repeat(64);
        var request = new TaskCenterTeachingArchiveRequest(assigned.lease(), row.inputHash, row.resolvedInputHash, List.of());
        assertSame(work, execution.authorizeTeachingArchive(row.id, request));

        var wrongHash = new TaskCenterTeachingArchiveRequest(assigned.lease(), row.inputHash, DIGEST, List.of());
        assertEquals(409, assertThrows(ServiceException.class, () -> execution.authorizeTeachingArchive(row.id, wrongHash)).getCode());
        row.leaseUntil = 0L;
        assertEquals(410, assertThrows(ServiceException.class, () -> execution.authorizeTeachingArchive(row.id, request)).getCode());
        Files.writeString(allowlist, "runId=" + RUN + "\n");
        assertEquals(403, assertThrows(ServiceException.class, () -> execution.authorizeTeachingArchive(row.id, request)).getCode());
    }

    @Test
    void disabledMissingInvalidOrDifferentBatchFilesDenyExactAccess() throws Exception {
        var disabled = new TaskCenterAccess(WORKER, FORMAL_OWNER, EXECUTOR);
        assertNull(disabled.onlineAcceptanceRun(TASK, SUBMISSION));
        Files.writeString(allowlist, "runId=different\n" + TASK + "/" + SUBMISSION + "\n");
        assertNull(access.onlineAcceptanceRun(TASK, SUBMISSION));
        Files.writeString(allowlist, "runId=" + RUN + "\n" + TASK + "/" + SUBMISSION + "\ninvalid\n");
        assertNull(access.onlineAcceptanceRun(TASK, SUBMISSION));
        Files.delete(allowlist);
        assertNull(access.onlineAcceptanceRun(TASK, SUBMISSION));
    }

    private TaskCenterRows.Work queued() {
        var row = new TaskCenterRows.Work();
        row.id = TASK;
        row.ownerUsername = "admin-test";
        row.ownerUserId = "130";
        row.protocolVersion = "task-center/v1";
        row.lifecycleState = "PENDING";
        row.currentExecutionId = "execution";
        row.currentSubmissionId = SUBMISSION;
        var candidate = new TaskCenterRows.Execution();
        candidate.id = row.currentExecutionId;
        candidate.workOrderId = TASK;
        candidate.submissionId = SUBMISSION;
        candidate.state = "QUEUED";
        var submission = new TaskCenterRows.Submission();
        submission.id = SUBMISSION;
        submission.workOrderId = TASK;
        submission.ownerUserId = row.ownerUserId;
        submission.configJson = "{}";
        when(mapper.pendingExecutions("admin-test", CAPABILITIES, PRODUCTION, true, TASK, SUBMISSION)).thenReturn(List.of(candidate));
        when(mapper.lockWork(TASK)).thenReturn(row);
        when(mapper.work(TASK)).thenReturn(row);
        when(mapper.lockExecution(candidate.id)).thenReturn(candidate);
        when(mapper.execution(candidate.id)).thenReturn(candidate);
        when(mapper.submission(SUBMISSION)).thenReturn(submission);
        return row;
    }

    private TaskCenterModels.Claim claim(String task, String submission) {
        return new TaskCenterModels.Claim(EXECUTOR, List.of("TASK_EXECUTION"), CAPABILITIES,
                "task-center/v1", PRODUCTION, "frozen-reference/v1", task, submission);
    }

    private static void login(long id, String name) {
        var user = new SysUser(id);
        user.setUserName(name);
        var principal = new LoginUser(id, 1L, user, Set.of("knowledge:client:execute"));
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(principal, null, List.of()));
    }
}
