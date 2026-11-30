package com.ruoyi.knowledge.taskcenter;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import java.util.List;
import org.junit.jupiter.api.Test;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.*;
import static org.junit.jupiter.api.Assertions.*;

class TaskCenterContinuationContextTest {
    @Test void compactV2KeepsFullExplicitFeedbackButNeverCopiesNestedContinuationOrManifest() {
        var work=new TaskCenterRows.Work(); work.id="task"; work.parentTaskId="parent";
        var submission=new TaskCenterRows.Submission(); submission.id="submission"; submission.inputHash="source-hash";
        submission.configJson=canonical(JSONObject.of("requirements","完整当前要求\n不得截断","attachments",List.of()));
        var explicit=JSONObject.of("kind","FEEDBACK","text","完整显式意见\n保留第二行","feedbackId","feedback-1","extra",JSONObject.of("preserve",true));
        var old=JSONObject.of("kind","CONTINUATION","continuationContext",JSONObject.of("context",JSONObject.of("nested","x".repeat(20000)),"contextHash","old"));
        submission.feedbackSnapshotJson=canonical(List.of(explicit,old)); String original=submission.feedbackSnapshotJson;
        var basis=new TaskCenterRows.Result(); basis.id="result"; basis.resultVersion=5; basis.manifestHash="manifest-hash"; basis.executionId="execution"; basis.manifestJson=canonical(JSONObject.of("large","y".repeat(20000)));
        var frozen=TaskCenterContinuationService.snapshot(work,submission,"本次完整补充",basis).getJSONObject(0).getJSONObject("continuationContext");
        assertEquals("task-continuation/v2",frozen.getString("schemaVersion")); var context=frozen.getJSONObject("context");
        assertEquals(hash(context),frozen.getString("contextHash")); assertEquals(new JSONArray(List.of(explicit)),context.getJSONArray("feedbackSnapshot"));
        assertEquals(object(submission.configJson),context.getJSONObject("specSnapshot")); assertEquals("source-hash",context.getString("inputHash"));
        assertEquals(JSONObject.of("resultId","result","resultVersion",5,"manifestHash","manifest-hash","executionId","execution"),context.getJSONObject("basedOnResult"));
        assertEquals(original,submission.feedbackSnapshotJson); assertFalse(canonical(frozen).contains("nested")); assertFalse(canonical(frozen).contains("large"));
    }
    @Test void fiftyNewSnapshotsStayFlatAndReferenceEachPreviousImmutableInputHash() {
        var work=new TaskCenterRows.Work(); work.id="task"; var submission=new TaskCenterRows.Submission();
        submission.id="source-0"; submission.configJson=canonical(JSONObject.of("requirements","固定完整要求","attachments",List.of()));
        submission.feedbackSnapshotJson="[]"; submission.inputHash=hash(input(object(submission.configJson),new JSONArray(),null));
        int firstSize=0;
        for (int i=1;i<=50;i++) {
            String sourceHash=submission.inputHash; var next=TaskCenterContinuationService.snapshot(work,submission,"本次补充",null);
            var snapshot=next.getJSONObject(0).getJSONObject("continuationContext"); var context=snapshot.getJSONObject("context");
            assertEquals(sourceHash,context.getString("inputHash")); assertTrue(context.getJSONArray("feedbackSnapshot").isEmpty());
            assertEquals(hash(context),snapshot.getString("contextHash"));
            int size=canonical(next).getBytes(java.nio.charset.StandardCharsets.UTF_8).length; if (i==1) { firstSize=size; }
            assertTrue(size<=firstSize+2,"Snapshot must not recursively copy previous contexts");
            submission.id="source-"+i; submission.feedbackSnapshotJson=canonical(next); submission.inputHash=hash(input(object(submission.configJson),next,null));
        }
    }
}
