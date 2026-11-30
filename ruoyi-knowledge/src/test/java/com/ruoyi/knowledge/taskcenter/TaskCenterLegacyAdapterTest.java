package com.ruoyi.knowledge.taskcenter;

import com.ruoyi.knowledge.clienttask.ClientTaskModels;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TaskCenterLegacyAdapterTest {
    @Test void allFourLegacyModesRoundtripWithoutPromotingOldRulesToSkillTemplate() {
        for (String mode : List.of("PRACTICE", "VARIANT", "INTAKE", "ERROR_COLLECTION")) {
            var original = new ClientTaskModels.Config("client-make/v1", mode, "旧标题", "保留旧要求", "MATH", "DAILY_CHECKIN",
                    new ClientTaskModels.Templates("42", "43"), true, List.of(new ClientTaskModels.Attachment("44", 1, "圈题备注")), "整卷选择说明",
                    new ClientTaskModels.ModeOptions(10,20,1,2,1,"学生甲"));
            var spec = TaskCenterLegacyAdapter.spec(original); assertEquals(mode, spec.taskType());
            assertEquals(original, TaskCenterLegacyAdapter.config(spec.raw())); assertNull(spec.taskTemplateRef());
            assertEquals("42", spec.layoutVersionId()); assertEquals("43", spec.parameters().getJSONObject("legacyConfig").getJSONObject("templates").getString("taskRuleVersionId"));
            assertEquals("ERROR_COLLECTION".equals(mode) ? "error-collection" : mode.toLowerCase(), spec.skillRef().skillId());
            if ("INTAKE".equals(mode)) {
                assertEquals(1, spec.deliverables().size()); assertEquals("JSON", spec.deliverables().get(0).format()); assertEquals("STRUCTURED", spec.deliverables().get(0).kind());
            } else { assertEquals(2, spec.deliverables().size()); assertEquals("PDF", spec.deliverables().get(0).format()); assertEquals("student", spec.deliverables().get(1).answerFor()); }
        }
    }
    @Test void canonicalReworkOverridesMappedFieldsAndKeepsOnlyUnmappedLegacyFields() {
        var original = new ClientTaskModels.Config("client-make/v1", "PRACTICE", "旧标题", "旧要求", "MATH", "DAILY_CHECKIN",
                new ClientTaskModels.Templates("42", "43"), true, List.of(new ClientTaskModels.Attachment("44", 1, "旧附件")), "旧版保留备注",
                new ClientTaskModels.ModeOptions(10,20,null,null,null,null));
        var next = TaskCenterLegacyAdapter.spec(original).raw(); next.put("title", "新标题"); next.put("requirements", "新要求"); next.put("layoutVersionId", "99");
        var parameters = next.getJSONObject("parameters"); parameters.put("subject", "SCIENCE"); parameters.put("exerciseTypeCode", "TOPIC");
        parameters.put("exerciseCount", 7); parameters.put("questionsPerExercise", 4); parameters.put("studentLabel", "新学生名");
        next.put("attachments", List.of()); next.put("deliverables", List.of(com.alibaba.fastjson2.JSONObject.of("key", "student", "kind", "FILE", "role", "STUDENT", "format", "PDF")));
        var projected = TaskCenterLegacyAdapter.config(next);
        assertEquals("新标题", projected.title()); assertEquals("新要求", projected.requirements()); assertEquals("SCIENCE", projected.subject()); assertEquals("TOPIC", projected.exerciseTypeCode());
        assertEquals(7, projected.modeOptions().copyCount()); assertEquals(4, projected.modeOptions().questionsPerCopy()); assertEquals("新学生名", projected.modeOptions().studentLabel());
        assertEquals("99", projected.templates().layoutVersionId()); assertEquals("43", projected.templates().taskRuleVersionId()); assertEquals("旧版保留备注", projected.selectionNote());
        assertEquals(List.of(), projected.attachments()); assertFalse(projected.includeAnswer());
        assertEquals("旧标题", parameters.getJSONObject("legacyConfig").getString("title"));
    }
    @Test void initialRoundtripRetainsNullContainersAndUnsetOptions() {
        for (String mode : List.of("PRACTICE", "VARIANT", "INTAKE", "ERROR_COLLECTION")) {
            var original = new ClientTaskModels.Config("client-make/v1", mode, null, null, "MATH", "TOPIC", null, false, null, null,
                    new ClientTaskModels.ModeOptions(null,null,null,null,null,null));
            assertEquals(original, TaskCenterLegacyAdapter.config(TaskCenterLegacyAdapter.spec(original).raw()));
        }
    }

}
