package com.ruoyi.knowledge.taskcenter;

import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.productlibrary.mapper.ProductLibraryMapper;
import com.ruoyi.knowledge.taskcenter.mapper.TaskCenterMapper;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.canonical;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.hash;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.hashText;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Draft proposals may omit unconfirmed quantities; publication still requires an executable specification. */
class TaskCenterProposalTest {
    private TaskCenterMapper mapper;
    private TaskCenterAccess access;
    private TaskCenterValidation validation;
    private TaskCenterRows.Asset asset;
    private PlatformTransactionManager manager;

    @BeforeEach void fixture() {
        mapper = mock(TaskCenterMapper.class);
        access = mock(TaskCenterAccess.class);
        when(access.workerOwner()).thenReturn("admin-test");
        when(access.username()).thenReturn("admin-test");
        when(access.ownerId()).thenReturn("3");
        validation = new TaskCenterValidation(mapper, new TaskCenterCatalog(), mock(ProductLibraryMapper.class), mock(com.ruoyi.knowledge.mapper.KbLayoutMapper.class));
        asset = new TaskCenterRows.Asset();
        asset.assetId = 1; asset.createBy = "admin-test"; asset.status = "READY"; asset.contentType = "image/png";
        when(mapper.assets(List.of(1L))).thenReturn(List.of(asset));
        manager = mock(PlatformTransactionManager.class);
        when(manager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
    }

    private TaskCenterModels.Spec spec(String type, JSONObject quantities) {
        return TaskCenterModels.Spec.fromJson(JSONObject.of("type", "adhoc", "taskType", type,
                "title", "", "requirements", "按参考资料制作", "parameters", quantities,
                "attachments", List.of(JSONObject.of("assetId", "1", "order", 1)),
                "deliverables", List.of(JSONObject.of("key", "student", "kind", "DOCUMENT", "role", "STUDENT", "format", "PDF"))));
    }

    private void rejects(Runnable call, int code) {
        assertEquals(code, assertThrows(ServiceException.class, call::run).getCode());
    }

    @Test void incompletePracticeProposalPreservesAbsentCountsAndRawHash() {
        var suggestion = spec("PRACTICE", JSONObject.of("subject", "MATH", "difficulty", "保持难度"));
        String before = canonical(suggestion.raw()); String beforeHash = hash(suggestion.raw());
        assertSame(suggestion.raw(), validation.proposal(suggestion, "admin-test"));
        assertFalse(suggestion.parameters().containsKey("exerciseCount"));
        assertFalse(suggestion.parameters().containsKey("questionsPerExercise"));
        assertEquals(before, canonical(suggestion.raw())); assertEquals(beforeHash, hash(suggestion.raw()));
        rejects(() -> validation.spec(suggestion, "admin-test"), 400);
    }

    @Test void partialPracticeCountsAreAllowedButPresentValuesAndCompleteTotalAreChecked() {
        assertDoesNotThrow(() -> validation.proposal(spec("PRACTICE", JSONObject.of("exerciseCount", 20)), "admin-test"));
        assertDoesNotThrow(() -> validation.proposal(spec("PRACTICE", JSONObject.of("questionsPerExercise", 10)), "admin-test"));
        for (var invalid : List.of(JSONObject.of("exerciseCount", 0), JSONObject.of("questionsPerExercise", 101),
                JSONObject.of("exerciseCount", null), JSONObject.of("exerciseCount", 20, "questionsPerExercise", 26))) {
            rejects(() -> validation.proposal(spec("PRACTICE", invalid), "admin-test"), 400);
        }
        var complete = spec("PRACTICE", JSONObject.of("exerciseCount", 20, "questionsPerExercise", 10));
        assertDoesNotThrow(() -> validation.proposal(complete, "admin-test"));
        assertDoesNotThrow(() -> validation.spec(complete, "admin-test"));
    }

    @Test void partialVariantRecipeDoesNotInventRatiosAndCannotBeSubmitted() {
        var partial = spec("VARIANT", JSONObject.of("originalCount", 0, "variantCount", 0));
        assertDoesNotThrow(() -> validation.proposal(partial, "admin-test"));
        assertFalse(partial.parameters().containsKey("extensionCount"));
        rejects(() -> validation.spec(partial, "admin-test"), 400);
        for (var invalid : List.of(JSONObject.of("variantCount", -1), JSONObject.of("extensionCount", 21),
                JSONObject.of("originalCount", 0, "variantCount", 0, "extensionCount", 0),
                JSONObject.of("originalCount", 20, "variantCount", 20, "extensionCount", 20))) {
            rejects(() -> validation.proposal(spec("VARIANT", invalid), "admin-test"), 400);
        }
        assertDoesNotThrow(() -> validation.spec(spec("VARIANT", JSONObject.of("originalCount", 1, "variantCount", 2, "extensionCount", 1)), "admin-test"));
    }

    @Test void proposalKeepsAssetOwnershipSkillAndDeliverableChecks() {
        var suggestion = spec("PRACTICE", new JSONObject());
        asset.createBy = "another-owner";
        rejects(() -> validation.proposal(suggestion, "admin-test"), 403);
        asset.createBy = "admin-test"; asset.status = "FAILED";
        rejects(() -> validation.proposal(suggestion, "admin-test"), 403);
        asset.status = "READY";
        suggestion.raw().put("type", "skill");
        suggestion.raw().put("skillRef", JSONObject.of("skillId", "missing", "skillVersion", "1"));
        rejects(() -> validation.proposal(TaskCenterModels.Spec.fromJson(suggestion.raw()), "admin-test"), 404);
        var invalidOutput = spec("PRACTICE", new JSONObject());
        invalidOutput.raw().put("deliverables", List.of(JSONObject.of("key", "teacher", "kind", "DOCUMENT", "role", "TEACHER", "format", "PDF", "answerFor", "missing")));
        rejects(() -> validation.proposal(TaskCenterModels.Spec.fromJson(invalidOutput.raw()), "admin-test"), 400);
    }

    @Test void finalSubmitRejectsIncompleteProposalBeforeCreatingAnyTask() {
        var tasks = new TaskCenterTaskService(mapper, access, validation, manager);
        var request = new TaskCenterModels.Submit("task-center/v1", "proposal-final", "WEB_FUNCTION", null, spec("PRACTICE", new JSONObject()));
        rejects(() -> tasks.submit(request), 400);
        verify(mapper, never()).insertWork(any());
        verify(mapper, never()).insertSubmission(any());
        verify(mapper, never()).insertExecution(any());
        verify(manager).rollback(any());
    }

    @Test void resolutionStoresIncompleteProposalAndSameKeyReadbackDoesNotRewriteIt() {
        var row = new TaskCenterRows.Draft();
        row.id = "draft"; row.state = "TRIAGING"; row.rowVersion = 2; row.draftRevision = 2; row.epoch = 1;
        row.executorId = "mac"; row.leaseTokenHash = hashText("lease"); row.leaseUntil = System.currentTimeMillis() + 60000;
        row.requestHash = "request-hash"; row.messagesJson = "[]";
        when(mapper.lockDraft("draft")).thenReturn(row);
        var drafts = new TaskCenterDraftService(mapper, access, validation, mock(TaskCenterExecutionService.class), 120, manager);
        var proposal = spec("PRACTICE", JSONObject.of("subject", "MATH")).raw();
        var request = new TaskCenterModels.DraftResolution("proposal-event", "1", new TaskCenterModels.Lease("mac", "1", "lease"),
                2, "request-hash", "ADHOC", proposal, null, null);
        var result = drafts.resolve("draft", request);
        assertEquals("PROPOSED", result.state()); assertEquals(hash(proposal), result.proposalHash());
        assertEquals(proposal, result.proposal()); assertFalse(result.proposal().getJSONObject("parameters").containsKey("exerciseCount"));
        row.leaseUntil = 0;
        var readback = drafts.resolve("draft", request);
        assertEquals(result, readback);
        verify(mapper, times(1)).updateDraft(row);
    }
}
