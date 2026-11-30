package com.ruoyi.knowledge.taskcenter;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.knowledge.clienttask.ClientTaskModels;
import com.ruoyi.knowledge.clienttask.mapper.ClientTaskMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.check;

/** Legacy HTTP inputs project into the same new task rows. Legacy workers never mutate new protocol rows. */
@Service
@ConditionalOnProperty(prefix="knowledge.task-center", name="enabled", havingValue="true")
public class TaskCenterLegacyAdapter {
    private final TaskCenterTaskService tasks;
    private final ClientTaskMapper legacy;
    public TaskCenterLegacyAdapter(TaskCenterTaskService tasks, ClientTaskMapper legacy) { this.tasks = tasks; this.legacy = legacy; }
    public boolean canonical(String taskId) {
        var work = legacy.work(taskId); if (work == null) { return false; }
        var submission = legacy.submission(work.currentSubmissionId); return submission != null && JSON.parseObject(submission.configJson).containsKey("taskType");
    }
    public ClientTaskModels.Receipt submit(ClientTaskModels.Submit request) {
        var spec = spec(request.config()); TaskCenterModels.Receipt receipt;
        if (request.workOrderId() == null) { receipt = tasks.submit(new TaskCenterModels.Submit("task-center/v1", request.operationKey(), "WEB_FUNCTION", null, spec)); }
        else {
            var view = tasks.get(request.workOrderId()); check(request.baseRevision() != null && view.revision() == request.baseRevision(), "制作记录版本已变化", 409);
            check(view.currentResult() != null && "AWAITING_CONFIRMATION".equals(view.state()), "新协议任务只能在待确认时显式回调，请使用任务中心", 409);
            var result = view.currentResult(); receipt = tasks.rework(view.taskId(), new TaskCenterModels.Rework(request.operationKey(), view.rowVersion(), result.resultId(), result.resultVersion(), result.manifestHash(), spec, List.of(), "来自旧页面的明确修改提交"));
        }
        var view = tasks.get(receipt.taskId()); return new ClientTaskModels.Receipt(receipt.taskId(), receipt.submissionId(), receipt.executionId(), view.revision(), mirror(receipt.state()), false);
    }
    static TaskCenterModels.Spec spec(ClientTaskModels.Config config) {
        check(config != null && "client-make/v1".equals(config.schemaVersion()), "旧版配置无效", 400); var parameters = JSON.parseObject(JSON.toJSONString(config.modeOptions()));
        parameters.put("exerciseCount", config.modeOptions().copyCount()); parameters.put("questionsPerExercise", config.modeOptions().questionsPerCopy());
        parameters.put("subject", config.subject()); parameters.put("exerciseTypeCode", config.exerciseTypeCode());
        parameters.put("legacyConfig", JSON.parseObject(JSON.toJSONString(config)));
        String skill = switch (config.mode()) { case "PRACTICE" -> "practice"; case "VARIANT" -> "variant"; case "INTAKE" -> "intake"; default -> "error-collection"; };
        var deliverables = new ArrayList<JSONObject>();
        if ("INTAKE".equals(config.mode())) { deliverables.add(JSONObject.of("key", "receipt", "kind", "STRUCTURED", "role", "RECEIPT", "format", "JSON")); }
        else {
            deliverables.add(JSONObject.of("key", "student", "kind", "FILE", "role", "STUDENT", "format", "PDF"));
            if (config.includeAnswer()) { deliverables.add(JSONObject.of("key", "teacher", "kind", "FILE", "role", "TEACHER", "format", "PDF", "answerFor", "student")); }
        }
        return TaskCenterModels.Spec.fromJson(JSONObject.of("type", "skill", "taskType", config.mode(), "skillRef", JSONObject.of("skillId", skill, "skillVersion", "1"),
                "title", config.title(), "requirements", config.requirements(), "parameters", parameters, "attachments", config.attachments() == null ? List.of() : JSON.parseArray(JSON.toJSONString(config.attachments())),
                "taskTemplateRef", null, "layoutVersionId", config.templates() == null ? null : config.templates().layoutVersionId(), "deliverables", deliverables));
    }
    public static ClientTaskModels.Config config(JSONObject current) {
        var parameters = current.getJSONObject("parameters"); if (parameters == null) { parameters = new JSONObject(); }
        var retained = parameters.getJSONObject("legacyConfig");
        var original = retained == null ? null : retained.toJavaObject(ClientTaskModels.Config.class);
        var baseline = original == null ? new JSONObject() : spec(original).raw();
        var oldTemplates = original == null ? null : original.templates();
        var templates = Objects.equals(current.get("layoutVersionId"), baseline.get("layoutVersionId")) && original != null
                ? oldTemplates : new ClientTaskModels.Templates(current.getString("layoutVersionId"), oldTemplates == null ? null : oldTemplates.taskRuleVersionId());
        var attachments = Objects.equals(current.get("attachments"), baseline.get("attachments")) && original != null
                ? original.attachments() : current.getList("attachments", ClientTaskModels.Attachment.class);
        var options = new ClientTaskModels.ModeOptions(parameters.getInteger("questionsPerExercise"), parameters.getInteger("exerciseCount"),
                parameters.getInteger("originalCount"), parameters.getInteger("variantCount"), parameters.getInteger("extensionCount"), parameters.getString("studentLabel"));
        boolean includeAnswer = original != null && hasAnswer(current) == hasAnswer(baseline) ? original.includeAnswer() : hasAnswer(current);
        return new ClientTaskModels.Config("client-make/v1", current.getString("taskType"), current.getString("title"), current.getString("requirements"),
                parameters.getString("subject"), parameters.getString("exerciseTypeCode"), templates, includeAnswer, attachments,
                original == null ? null : original.selectionNote(), options);
    }
    private static boolean hasAnswer(JSONObject spec) {
        var outputs = spec.getJSONArray("deliverables");
        return outputs != null && outputs.stream().anyMatch(value -> {
            var role = ((JSONObject)value).getString("role"); return "TEACHER".equals(role) || "ANSWER".equals(role);
        });
    }
    private String mirror(String state) { return switch (state) { case "PENDING" -> "QUEUED"; case "AWAITING_CONFIRMATION" -> "RESULT_READY"; case "TERMINATED" -> "CANCELLED"; default -> state; }; }
}
