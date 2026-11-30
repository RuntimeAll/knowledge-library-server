package com.ruoyi.knowledge.taskcenter;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.storage.IKbAssetService;
import com.ruoyi.knowledge.taskcenter.mapper.TaskCenterMapper;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TaskCenterExactClaimTest {
    private static final String TASK = "12345678-aaaa-bbbb-cccc-123456789012";
    private static final String SUBMISSION = "12345678-aaaa-bbbb-cccc-123456789013";
    private static final String NEW_SUBMISSION = "12345678-aaaa-bbbb-cccc-123456789014";
    private static final String EXECUTOR = "knowledge-development-v1";
    private static final String RUN = "prd102-exact-test";
    private static final String DIGEST = "a".repeat(64);
    private static final List<TaskCenterModels.Capability> CAPABILITIES =
            List.of(new TaskCenterModels.Capability("practice", "1", List.of("PRACTICE")));
    private static final List<TaskCenterModels.ProductionCapability> PRODUCTION =
            List.of(new TaskCenterModels.ProductionCapability("practice-g4", "1", DIGEST, DIGEST, DIGEST));
    private final TaskCenterMapper mapper = mock(TaskCenterMapper.class);
    private final TaskCenterAccess access = mock(TaskCenterAccess.class);
    private final TaskCenterTaskService tasks = mock(TaskCenterTaskService.class);
    private final IKbAssetService assets = mock(IKbAssetService.class);
    private final TaskCenterExecutionService execution = new TaskCenterExecutionService(mapper, access, tasks,
            null, assets, null, null, "isolated-unit-test-lease-secret", 120, RUN);

    @Test
    void exactIdsMustBeSuppliedTogetherBeforeQueryingTheQueue() {
        assertEquals(400, assertThrows(ServiceException.class, () -> execution.claim(claim(TASK, null))).getCode());
        assertEquals(400, assertThrows(ServiceException.class, () -> execution.claim(claim(null, SUBMISSION))).getCode());
        verifyNoInteractions(mapper);
    }

    @Test
    void lockedCurrentSubmissionChangeCannotClaimAnotherExecution() {
        when(access.isDedicatedDevelopmentBinding()).thenReturn(true);
        when(access.workerOwner()).thenReturn("admin-test");
        when(assets.validateTestRunId(RUN)).thenReturn(RUN);
        var candidate = new TaskCenterRows.Execution();
        candidate.id = "execution";
        candidate.workOrderId = TASK;
        when(mapper.pendingExecutions("admin-test", CAPABILITIES, PRODUCTION, false, TASK, SUBMISSION))
                .thenReturn(List.of(candidate));
        var lockedWork = new TaskCenterRows.Work();
        lockedWork.id = TASK;
        lockedWork.currentExecutionId = candidate.id;
        lockedWork.currentSubmissionId = NEW_SUBMISSION;
        var lockedExecution = new TaskCenterRows.Execution();
        lockedExecution.id = candidate.id;
        lockedExecution.submissionId = NEW_SUBMISSION;
        lockedExecution.state = "QUEUED";
        when(mapper.lockWork(TASK)).thenReturn(lockedWork);
        when(mapper.lockExecution(candidate.id)).thenReturn(lockedExecution);

        assertEquals(409, assertThrows(ServiceException.class, () -> execution.claim(claim(TASK, SUBMISSION))).getCode());
        verify(mapper, never()).updateExecution(any());
        verifyNoInteractions(tasks);
    }

    private TaskCenterModels.Claim claim(String task, String submission) {
        return new TaskCenterModels.Claim(EXECUTOR, List.of("TASK_EXECUTION"), CAPABILITIES,
                "task-center/v1", PRODUCTION, null, task, submission);
    }
}
