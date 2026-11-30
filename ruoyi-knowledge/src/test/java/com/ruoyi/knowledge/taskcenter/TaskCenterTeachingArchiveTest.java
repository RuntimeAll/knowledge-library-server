package com.ruoyi.knowledge.taskcenter;

import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.dto.KbAgentProductCompositionRequest;
import com.ruoyi.knowledge.productlibrary.AgentProductCompositionService;
import com.ruoyi.knowledge.productlibrary.ProductLibraryModels.VersionView;
import com.ruoyi.knowledge.productlibrary.ProductLibraryRows;
import com.ruoyi.knowledge.productlibrary.mapper.ProductLibraryMapper;
import com.ruoyi.knowledge.taskcenter.mapper.TaskCenterMapper;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TaskCenterTeachingArchiveTest {
    private static final String EXECUTION = "12345678-aaaa-bbbb-cccc-123456789012";
    private static final String HASH = "b".repeat(64);
    private static final String OWNER = "admin-test";
    private final TaskCenterExecutionService executions = mock(TaskCenterExecutionService.class);
    private final TaskCenterMapper mapper = mock(TaskCenterMapper.class);
    private final ProductLibraryMapper library = mock(ProductLibraryMapper.class);
    private final AgentProductCompositionService compositions = mock(AgentProductCompositionService.class);
    private final TaskCenterTeachingArchiveService service = new TaskCenterTeachingArchiveService(executions, mapper, library, compositions);
    private final TaskCenterRows.Work work = new TaskCenterRows.Work();
    private final TaskCenterRows.Submission submission = new TaskCenterRows.Submission();

    @BeforeEach
    void configureApprovedScope() {
        work.id = "task";
        work.taskType = "PRACTICE";
        work.ownerUsername = OWNER;
        work.ownerUserId = "130";
        work.currentSubmissionId = "submission";
        work.displayTitle = "四上简便运算";
        submission.id = work.currentSubmissionId;
        submission.workOrderId = work.id;
        submission.ownerUserId = work.ownerUserId;
        configureDeliverables("TEACHER");
        when(executions.authorizeTeachingArchive(eq(EXECUTION), any())).thenReturn(work);
        when(mapper.submission(work.currentSubmissionId)).thenReturn(submission);
        when(mapper.assets(List.of(10L, 11L))).thenReturn(List.of(asset(10, "student"), asset(11, "answer")));
    }

    @Test
    void publishesOnlyAsVerifiedOwnerWithCompleteStudentTeacherPair() {
        var published = new VersionView("version", "group", 1, "READY", List.of(), 0, null);
        when(compositions.archive(any(), eq(OWNER))).thenReturn(published);
        var request = request("TEACHER");

        assertEquals(published, service.archive(EXECUTION, request));

        var arg = ArgumentCaptor.forClass(KbAgentProductCompositionRequest.class);
        verify(compositions).archive(arg.capture(), eq(OWNER));
        var archived = arg.getValue();
        assertEquals("prd102-comp:" + EXECUTION, archived.externalKey());
        assertEquals("SPECIAL_PRACTICE", archived.resourceType());
        assertEquals(List.of("MAIN", "ANSWER_INLINE"), archived.files().stream().map(f -> f.role()).toList());
        assertNull(archived.questionRefs());
        verifyNoInteractions(library);
    }

    @Test
    void rejectsAnotherExecutionAssetEvenIfItBelongsToSameOwner() {
        var other = asset(11, "answer");
        other.externalKey = TaskCenterGradingAssets.externalKey("other-execution", "file-answer");
        when(mapper.assets(List.of(10L, 11L))).thenReturn(List.of(asset(10, "student"), other));
        assertEquals(403, assertThrows(ServiceException.class, () -> service.archive(EXECUTION, request("TEACHER"))).getCode());
        verifyNoInteractions(compositions);
    }

    @Test
    void rejectsUnexpectedAnswerPositionAndMissingBytes() {
        assertEquals(422, assertThrows(ServiceException.class, () -> service.archive(EXECUTION, request("ANSWER"))).getCode());
        var changed = asset(10, "student");
        changed.fileSize++;
        when(mapper.assets(List.of(10L, 11L))).thenReturn(List.of(changed, asset(11, "answer")));
        assertEquals(422, assertThrows(ServiceException.class, () -> service.archive(EXECUTION, request("TEACHER"))).getCode());
        verifyNoInteractions(compositions);
    }

    @Test
    void variantContinuationUsesExactlyFrozenGroupVersionAndRole() {
        work.taskType = "VARIANT";
        configureDeliverables("ANSWER");
        work.relationType = "CONTINUED";
        submission.basedOnResultId = "old-result";
        var parent = new TaskCenterRows.Work();
        parent.id = "parent";
        parent.taskType = "VARIANT";
        parent.ownerUsername = OWNER;
        parent.ownerUserId = "130";
        var result = new TaskCenterRows.Result();
        result.id = "old-result";
        result.workOrderId = parent.id;
        result.productWorkId = "old-group";
        result.productVersionId = "old-version";
        var previous = new ProductLibraryRows.Version();
        previous.id = result.productVersionId;
        previous.workId = result.productWorkId;
        previous.createBy = OWNER;
        previous.state = "READY";
        when(mapper.result(result.id)).thenReturn(result);
        when(mapper.work(parent.id)).thenReturn(parent);
        when(mapper.historyScope(work.id, parent.id)).thenReturn(1);
        when(library.version(result.productVersionId)).thenReturn(previous);
        when(library.members(List.of(previous.id))).thenReturn(List.of(member("MAIN", 70L), member("ANSWER_ONLY", 71L)));

        service.archive(EXECUTION, request("ANSWER"));

        var arg = ArgumentCaptor.forClass(KbAgentProductCompositionRequest.class);
        verify(compositions).archive(arg.capture(), eq(OWNER));
        var archived = arg.getValue();
        assertEquals("VARIANT_PRACTICE", archived.resourceType());
        assertEquals(result.productWorkId, archived.priorWorkId());
        assertEquals(result.productVersionId, archived.priorVersionId());
        assertEquals(List.of("70", "71"), archived.files().stream().map(f -> f.previousProductId()).toList());
        assertEquals("ANSWER_ONLY", archived.files().get(1).role());
    }

    private void configureDeliverables(String answer) {
        submission.configJson = JSONObject.of("taskType", work.taskType, "parameters", JSONObject.of("subject", "MATH"),
                "productionCapabilityRef", JSONObject.of("mappingId", "frozen"), "deliverables",
                List.of(JSONObject.of("role", "STUDENT", "format", "PDF"),
                        JSONObject.of("role", answer, "format", "PDF"))).toJSONString();
    }

    private static TaskCenterTeachingArchiveRequest request(String answer) {
        return new TaskCenterTeachingArchiveRequest(new TaskCenterModels.Lease("mac", "1", "unit-test"), HASH, HASH,
                List.of(new TaskCenterTeachingArchiveRequest.FileInput("student", "10", "STUDENT", HASH, 500L, 5, null),
                        new TaskCenterTeachingArchiveRequest.FileInput("answer", "11", answer, HASH, 500L, 5, "student")));
    }

    private static TaskCenterRows.Asset asset(long id, String fileId) {
        var asset = new TaskCenterRows.Asset();
        asset.assetId = id;
        asset.createBy = OWNER;
        asset.status = "READY";
        asset.purpose = "PRODUCT_ORIGINAL";
        asset.contentType = "application/pdf";
        asset.sha256 = HASH;
        asset.fileSize = 500L;
        asset.externalKey = TaskCenterGradingAssets.externalKey(EXECUTION, "file-" + fileId);
        return asset;
    }

    private static ProductLibraryRows.Member member(String role, long id) {
        var member = new ProductLibraryRows.Member();
        member.role = role;
        member.contentType = "application/pdf";
        member.productId = id;
        return member;
    }
}
