package com.ruoyi.knowledge.taskcenter;

import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.common.core.domain.model.LoginUser;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.SecurityUtils;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** Configuration schema and verified execution eligibility are separate projections. */
@Service
public class TaskCenterCatalog {
    private List<TaskCenterConfigSchemas.Entry> entries = TaskCenterConfigSchemas.SEEDS;
    private TaskCenterProductionRegistry production = TaskCenterProductionRegistry.load(null);
    private String acceptanceOwnerId = "";
    private String workerOwner = "";

    @Value("${knowledge.task-center.type-extensions:}")
    void configureTypes(String extensions) { entries = TaskCenterConfigSchemas.entries(extensions); }

    @Value("${knowledge.task-center.production-registry:}")
    void configureProduction(String registryPath) { production = TaskCenterProductionRegistry.load(registryPath); }

    @Value("${knowledge.task-center.online-acceptance-owner-id:}")
    void configureAcceptanceOwner(String ownerId) {
        TaskCenterJson.check(ownerId.isBlank() || ownerId.matches("[1-9][0-9]{0,18}"), "线上验收账号ID无效", 400);
        acceptanceOwnerId = ownerId;
    }

    @Value("${knowledge.task-center.owner-username:}")
    void configureWorkerOwner(String ownerUsername) { workerOwner = ownerUsername; }

    public List<TaskCenterModels.Skill> list(String keyword) { return list(keyword, null); }
    public List<TaskCenterModels.Skill> list(String keyword, String subject) {
        return entries.stream().filter(s -> keyword == null || s.displayName().contains(keyword) || s.skillId().contains(keyword))
                .map(entry -> skill(entry, subject)).toList();
    }

    public TaskCenterModels.SkillSchema schema(String id, String version) { return schema(id, version, null); }
    public TaskCenterModels.SkillSchema schema(String id, String version, String subject) {
        var entry = entries.stream().filter(s -> s.skillId().equals(id) && (version == null || "1".equals(version))).findFirst()
                .orElseThrow(() -> new ServiceException("功能登记不存在", 404));
        return new TaskCenterModels.SkillSchema(skill(entry, subject), List.of("type", "taskType", "parameters", "deliverables"),
                List.of("PDF", "HTML", "JSON", "TEXT"), true, entry.fields());
    }

    public boolean registered(String type) { return type != null && entries.stream().anyMatch(entry -> type.equals(entry.taskType())); }

    boolean validateParameters(String type, String version, JSONObject parameters, boolean complete) {
        if (version == null) { return false; }
        var entry = entry(type);
        TaskCenterJson.check(version.equals(entry.schemaVersion()), "此资料类型的配置版本未登记", 400);
        TaskCenterConfigSchemas.validate(entry, parameters, complete);
        return true;
    }

    public void validateDefaults(String type, String version, JSONObject parameters) {
        TaskCenterJson.check(version != null && validateParameters(type, version, parameters, false),
                "此资料类型没有可保存的配置协议", 400);
    }

    TaskCenterModels.ProductionCapability freeze(TaskCenterModels.Spec spec) {
        TaskCenterJson.check(registryAvailable(spec.taskType()), "当前账号没有绑定可领取专业制作的执行端，草稿已保留", 409);
        return production.require(spec);
    }

    TaskCenterModels.ProductionCapability specialized(TaskCenterModels.Spec spec) {
        return registryAvailable(spec.taskType()) ? production.specialized(spec) : null;
    }

    TaskCenterModels.ProductionCapability compatibility(String type, String ownerUsername) {
        if (workerOwner.isBlank() || !workerOwner.equals(ownerUsername) || !registered(type)
                || !TaskCenterCompatibility.validTaskType(type)) { return null; }
        return production.compatibility();
    }

    private boolean boundViewer() {
        var authentication = SecurityUtils.getAuthentication();
        return authentication != null && authentication.isAuthenticated() && !workerOwner.isBlank()
                && authentication.getPrincipal() instanceof LoginUser user && workerOwner.equals(user.getUsername());
    }

    private boolean registryAvailable(String taskType) {
        if ("ADHOC".equals(taskType)) { return true; }
        var authentication = SecurityUtils.getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof LoginUser user)) { return false; }
        return (!workerOwner.isBlank() && workerOwner.equals(user.getUsername()))
                || (acceptanceOwnerId.equals(String.valueOf(user.getUserId()))
                && TaskCenterOnlineAcceptance.OWNER.equals(user.getUsername()));
    }

    private TaskCenterConfigSchemas.Entry entry(String type) {
        return entries.stream().filter(e -> e.taskType().equals(type)).findFirst()
                .orElseThrow(() -> new ServiceException("资料处理类型未登记", 400));
    }

    private TaskCenterModels.Skill skill(TaskCenterConfigSchemas.Entry entry, String subject) {
        String type = entry.taskType();
        boolean available = registryAvailable(type);
        boolean compatibility = boundViewer() && compatibility(type, workerOwner) != null;
        boolean ready = compatibility || "ADHOC".equals(type) || available && (subject == null
                ? entry.subjects().stream().anyMatch(s -> production.ready(type, s))
                : production.ready(type, subject));
        var criteria = available ? production.criteria(type, subject) : List.<TaskCenterModels.ExecutionCriteria>of();
        return new TaskCenterModels.Skill(entry.skillId(), "1", entry.displayName(), type, "task-center/v1",
                entry.schemaVersion(), entry.core(), entry.subjects(), ready, criteria, compatibility);
    }
}
