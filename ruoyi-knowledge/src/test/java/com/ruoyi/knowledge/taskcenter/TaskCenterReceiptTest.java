package com.ruoyi.knowledge.taskcenter;

import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.knowledge.taskcenter.mapper.TaskCenterMapper;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TaskCenterReceiptTest {
    @Test void historicalReceiptMissingHashProjectsStoredOriginalHashWithoutChangingItsJson() {
        var mapper = mock(TaskCenterMapper.class); var access = mock(TaskCenterAccess.class); when(access.ownerId()).thenReturn("900101");
        var service = new TaskCenterTaskService(mapper, access, mock(TaskCenterValidation.class), mock(PlatformTransactionManager.class));
        var work = new TaskCenterRows.Work(); work.id="historical"; work.lifecycleState="TERMINATED"; work.rowVersion=99;
        var submission = new TaskCenterRows.Submission(); submission.id="original-submission"; submission.workOrderId=work.id; submission.ownerUserId="900101"; submission.operationKey="original-key"; submission.requestHash="a".repeat(64);
        var action = new TaskCenterRows.Action(); action.workOrderId=work.id; action.requestHash=submission.requestHash;
        action.responseJson=TaskCenterJson.canonical(JSONObject.of("taskId",work.id,"operationKey",submission.operationKey,"action","SUBMITTED","decision","APPLIED","state","PENDING","rowVersion","1","submissionId",submission.id,"executionId","original-execution"));
        String immutableJson=action.responseJson; assertFalse(immutableJson.contains("requestHash"));
        when(mapper.work(work.id)).thenReturn(work); when(mapper.submissionKey("900101",submission.operationKey)).thenReturn(submission);
        when(mapper.action(work.id,"USER","900101",submission.operationKey)).thenReturn(action);
        var byCommand=service.operation(work.id,submission.operationKey); var bySubmission=service.submissionOperation(submission.operationKey);
        assertEquals(action.requestHash,byCommand.requestHash()); assertEquals(byCommand,bySubmission); assertEquals("PENDING",byCommand.state()); assertEquals("1",byCommand.rowVersion());
        assertEquals(immutableJson,action.responseJson); verify(mapper,never()).updateWork(any()); verify(mapper,never()).insertAction(any());
        action.requestHash=null; assertEquals(submission.requestHash,service.submissionOperation(submission.operationKey).requestHash());
    }
}
