package com.ruoyi.knowledge.taskcenter;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.clienttask.ClientTaskModels;
import com.ruoyi.knowledge.clienttask.mapper.ClientTaskMapper;
import com.ruoyi.knowledge.layout.KbExperienceVersion;
import com.ruoyi.knowledge.mapper.KbLayoutMapper;
import com.ruoyi.knowledge.productlibrary.mapper.ProductLibraryMapper;
import com.ruoyi.knowledge.taskcenter.mapper.TaskCenterMapper;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

class TaskCenterLayoutTemplateTest {
    private final TaskCenterMapper mapper = mock(TaskCenterMapper.class);
    private final KbLayoutMapper layouts = mock(KbLayoutMapper.class);
    private final TaskCenterValidation validation = new TaskCenterValidation(
            mapper, new TaskCenterCatalog(), mock(ProductLibraryMapper.class), layouts);

    private TaskCenterModels.Spec spec(String versionId) {
        var raw = JSONObject.of("type", "adhoc", "taskType", "ADHOC",
                "requirements", "保留完整资料", "parameters", new JSONObject(),
                "attachments", List.of(), "deliverables", List.of(
                        JSONObject.of("key", "file", "kind", "FILE", "role", "OUTPUT", "format", "PDF")));
        if (versionId != null) { raw.put("layoutVersionId", versionId); }
        return TaskCenterModels.Spec.fromJson(raw);
    }

    private void version(String schema) {
        var version = new KbExperienceVersion();
        version.setId(7L); version.setSchemaVersion(schema);
        when(layouts.version(7L)).thenReturn(version);
    }

    @Test
    void omittedLayoutRemainsOptionalAndDoesNotQueryTemplates() {
        var spec = spec(null);
        assertSame(spec.raw(), validation.spec(spec, "tester"));
        assertSame(spec.raw(), validation.proposal(spec, "tester"));
        verifyNoInteractions(layouts);
    }

    @Test
    void nativeLayoutIsReadByExactIdWithoutChangingTheFrozenSpec() {
        version("kb-layout-template/v1");
        var spec = spec("7"); String before = TaskCenterJson.canonical(spec.raw());
        assertSame(spec.raw(), validation.spec(spec, "tester"));
        assertSame(spec.raw(), validation.proposal(spec, "tester"));
        assertEquals(before, TaskCenterJson.canonical(spec.raw()));
        verify(layouts, times(2)).version(7L);
        verifyNoMoreInteractions(layouts);
    }

    @Test
    void sourceOtherProtocolsMissingAndInvalidIdsAreRejectedByTheSameSpecGuard() {
        for (String schema : List.of("kb-source-template/v1", "unknown/v1")) {
            version(schema);
            assertEquals(400, assertThrows(ServiceException.class,
                    () -> validation.spec(spec("7"), "tester")).getCode());
            assertEquals(400, assertThrows(ServiceException.class,
                    () -> validation.proposal(spec("7"), "tester")).getCode());
        }
        when(layouts.version(7L)).thenReturn(null);
        assertEquals(400, assertThrows(ServiceException.class,
                () -> validation.spec(spec("7"), "tester")).getCode());
        assertEquals(400, assertThrows(ServiceException.class,
                () -> validation.spec(spec("invalid"), "tester")).getCode());
    }

    private TaskCenterTaskService tasks() {
        var access = mock(TaskCenterAccess.class);
        when(access.ownerId()).thenReturn("3"); when(access.username()).thenReturn("tester");
        var transactions = mock(PlatformTransactionManager.class);
        when(transactions.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        return new TaskCenterTaskService(mapper, access, validation, transactions);
    }

    @Test
    void directSubmissionAndLegacyAdapterCannotCreateTasksWithASourceLayout() {
        version("kb-source-template/v1");
        var tasks = tasks();
        assertEquals(400, assertThrows(ServiceException.class, () -> tasks.submit(
                new TaskCenterModels.Submit("task-center/v1", "source-direct", "WEB_FUNCTION",
                        null, spec("7")))).getCode());
        var config = new ClientTaskModels.Config("client-make/v1", "PRACTICE", "测试", "保留难度",
                "MATH", "STANDARD", new ClientTaskModels.Templates("7", null), true, List.of(), "",
                new ClientTaskModels.ModeOptions(1, 1, null, null, null, null));
        var adapter = new TaskCenterLegacyAdapter(tasks, mock(ClientTaskMapper.class));
        assertEquals(400, assertThrows(ServiceException.class, () -> adapter.submit(
                new ClientTaskModels.Submit("source-adapter", config, null, null))).getCode());
        verify(mapper, never()).insertWork(any());
        verify(mapper, never()).insertSubmission(any());
        verify(mapper, never()).insertExecution(any());
    }

    @Test
    void manualContinuationAndQueuedActivationRevalidateTheSourceLayoutBeforeWrites() {
        version("kb-source-template/v1");
        var tasks = mock(TaskCenterTaskService.class);
        var work = new TaskCenterRows.Work();
        work.id = "task"; work.ownerUsername = "tester"; work.currentSubmissionId = "submission";
        when(tasks.locked("task")).thenReturn(work);
        var submission = new TaskCenterRows.Submission();
        submission.configJson = TaskCenterJson.canonical(spec("7").raw());
        when(mapper.submission("submission")).thenReturn(submission);
        var continuations = new TaskCenterContinuationService(
                mapper, tasks, mock(TaskCenterAccess.class), validation);
        assertEquals(400, assertThrows(ServiceException.class, () -> continuations.continueTask(
                "task", new TaskCenterModels.Continue("continue-source", "1", "补充要求", List.of()))).getCode());
        var queued = new TaskCenterRows.Action();
        queued.requestJson = TaskCenterJson.canonical(JSONObject.of("nextSpec", spec("7").raw(), "supplement", "补充要求"));
        assertEquals(400, assertThrows(ServiceException.class, () -> continuations.activateQueued(
                work, new TaskCenterRows.Result(), queued)).getCode());
        verify(mapper, never()).insertSubmission(any());
        verify(mapper, never()).insertExecution(any());
        verify(mapper, never()).updateWork(any());
    }
}
