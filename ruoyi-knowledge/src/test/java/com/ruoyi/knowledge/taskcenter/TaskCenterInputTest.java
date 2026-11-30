package com.ruoyi.knowledge.taskcenter;

import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.taskcenter.mapper.TaskCenterMapper;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.canonical;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TaskCenterInputTest {
    TaskCenterMapper mapper; TaskCenterInputService inputs; TaskCenterRows.Work work; TaskCenterRows.Execution execution;
    TaskCenterRows.Submission submission; TaskCenterRows.Asset asset;
    @BeforeEach void fixture() {
        mapper=mock(TaskCenterMapper.class); var access=mock(TaskCenterAccess.class); when(access.workerOwner()).thenReturn("owner"); inputs=new TaskCenterInputService(mapper,access);
        work=new TaskCenterRows.Work(); work.id="task"; work.ownerUserId="900101"; work.ownerUsername="owner"; work.currentExecutionId="execution";
        work.currentSubmissionId="submission"; work.lifecycleState="RUNNING"; work.protocolVersion="task-center/v1"; when(mapper.work("task")).thenReturn(work);
        execution=new TaskCenterRows.Execution(); execution.id="execution"; execution.workOrderId="task"; execution.submissionId="submission";
        execution.executorId="mac"; execution.state="RUNNING"; execution.leaseUntil=System.currentTimeMillis()+60000; when(mapper.execution("execution")).thenReturn(execution);
        submission=new TaskCenterRows.Submission(); submission.id="submission"; submission.ownerUserId="900101"; submission.workOrderId="task";
        submission.configJson=canonical(JSONObject.of("attachments",List.of(JSONObject.of("assetId","1","order",1)))); when(mapper.submission("submission")).thenReturn(submission);
        asset=new TaskCenterRows.Asset(); asset.assetId=1; asset.createBy="owner"; asset.status="READY"; asset.originalName="reference.pdf";
        asset.contentType="application/pdf"; asset.fileSize=3; asset.sha256="a".repeat(64); when(mapper.assets(List.of(1L))).thenReturn(List.of(asset));
    }
    @Test void rejectsForeignNotReadyAndMissingReferenceAssets() {
        assertEquals(1,inputs.files(work,submission).size()); asset.createBy="another-owner";
        assertEquals(403,assertThrows(ServiceException.class,()->inputs.file("execution","1","mac")).getCode());
        asset.createBy="owner"; asset.status="DELETED"; assertEquals(403,assertThrows(ServiceException.class,()->inputs.file("execution","1","mac")).getCode());
        when(mapper.assets(List.of(1L))).thenReturn(List.of()); assertEquals(404,assertThrows(ServiceException.class,()->inputs.file("execution","1","mac")).getCode());
    }
    @Test void rejectsUnboundOwnerOldExecutionAndAssetOutsideFrozenSpecBeforeReadingAnyAsset() {
        work.ownerUsername="another-owner"; assertEquals(403,assertThrows(ServiceException.class,()->inputs.file("execution","1","mac")).getCode());
        work.ownerUsername="owner"; work.currentExecutionId="new-execution"; assertEquals(409,assertThrows(ServiceException.class,()->inputs.file("execution","1","mac")).getCode());
        work.currentExecutionId="execution"; execution.executorId="another-mac"; assertEquals(403,assertThrows(ServiceException.class,()->inputs.file("execution","1","mac")).getCode());
        execution.executorId="mac"; assertEquals(403,assertThrows(ServiceException.class,()->inputs.file("execution","2","mac")).getCode());
        verify(mapper,never()).assets(anyList());
    }
    @Test void emptyReferencesNeverQueryAllAssets() {
        submission.configJson=canonical(JSONObject.of("attachments",List.of())); assertTrue(inputs.files(work,submission).isEmpty()); verify(mapper,never()).assets(anyList());
    }
}
