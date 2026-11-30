package com.ruoyi.knowledge.taskcenter;

import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.SecurityUtils;
import com.ruoyi.knowledge.layout.KbExperienceApplicabilityService;
import com.ruoyi.knowledge.layout.KbLayoutProtocol;
import com.ruoyi.knowledge.taskcenter.mapper.TaskCenterMapper;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.check;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.hash;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.number;

@Service
public class TaskCenterTemplateSelection {
    private final KbExperienceApplicabilityService applicability;
    private final TaskCenterMapper mapper;

    public TaskCenterTemplateSelection(KbExperienceApplicabilityService applicability, TaskCenterMapper mapper) {
        this.applicability = applicability;
        this.mapper = mapper;
    }

    static Long logicalId(Object value) {
        if (value == null) { return null; }
        check(value instanceof JSONObject, "资料模板选择格式无效", 400);
        var selected = (JSONObject) value;
        check(selected.size() == 2 && selected.get("templateId") instanceof String
                && "LATEST_PUBLISHED".equals(selected.get("policy")), "请选择资料模板目录及最新发布版", 400);
        long id = number(selected.getString("templateId"));
        check(id > 0, "资料模板目录无效", 400);
        return id;
    }

    public void freeze(JSONObject spec, TaskCenterModels.Spec editable, Long templateId) {
        freeze(spec, editable, templateId, false);
    }

    void freeze(JSONObject spec, TaskCenterModels.Spec editable, Long templateId, boolean compatibility) {
        check(SecurityUtils.hasPermi("knowledge:experience:query") || SecurityUtils.hasPermi("knowledge:render:add"),
                "没有资料模板取用权限", 403);
        var p = editable.parameters();
        var exerciseType = p.getString("exerciseTypeCode");
        if (compatibility && exerciseType == null) { exerciseType = "STANDARD"; }
        var version = applicability.requireLatest(editable.taskType(), exerciseType, templateId,
                p.getString("subject"), p.getString("textbookVersion"), p.getString("grade"), p.getString("term"));
        check(List.of("kb-layout-template/v1", "kb-source-template/v1").contains(version.getSchemaVersion()),
                "所选模板协议未适配，请改选或清空", 409);
        var fields = new JSONObject();
        for (var field : version.getFieldSchema()) {
            if (p.get(field.getKey()) != null) { fields.put(field.getKey(), p.get(field.getKey())); }
            if ("title".equals(field.getKey()) && editable.title() != null && !editable.title().isBlank()) {
                fields.put(field.getKey(), editable.title());
            }
        }
        JSONObject resolved;
        try { resolved = KbLayoutProtocol.parameters(version, fields, !compatibility); }
        catch (ServiceException ex) { throw new ServiceException("所选最新模板配置需要核对：" + ex.getMessage(), 409); }
        var versionId = String.valueOf(version.getId());
        var ref = JSONObject.of("versionId", versionId, "schemaVersion", version.getSchemaVersion(),
                "definitionHash", version.getDefinitionHash());
        var snapshot = new JSONObject(ref);
        snapshot.put("experienceId", String.valueOf(templateId));
        snapshot.put("applicabilityHash", version.getApplicabilityHash());
        // The layout protocol has decimal values. Freeze its exact JSON documents as strings so
        // the existing task C14N (safe integers only) is preserved for both old and new tasks.
        snapshot.put("definitionJson", version.getDefinitionJson());
        snapshot.put("fieldSchemaJson", version.getFieldSchemaJson());
        snapshot.put("defaultValuesJson", version.getDefaultValuesJson());
        snapshot.put("resolvedValuesJson", KbLayoutProtocol.json(resolved));
        var resources = version.getAssets();
        check(resources.size() <= 64, "模板资源超出允许数量", 409);
        if ("kb-source-template/v1".equals(version.getSchemaVersion())) {
            var definition = version.getDefinition();
            check(definition != null && definition.getSource() != null
                    && resources.stream().anyMatch(a -> Objects.equals(a.getResourceKey(), definition.getSource().getEntryResourceKey()))
                    && resources.stream().anyMatch(a -> Objects.equals(a.getResourceKey(), definition.getSource().getManifestResourceKey())),
                    "源模板的入口或清单资源缺失", 409);
        }
        var ids = resources.stream().map(a -> a.getAssetId()).distinct().toList();
        var assets = ids.isEmpty() ? List.<TaskCenterRows.Asset>of() : mapper.assets(ids);
        var byId = assets.stream().collect(Collectors.toMap(a -> a.assetId, Function.identity()));
        var files = resources.stream().map(resource -> {
            var asset = byId.get(resource.getAssetId());
            check(asset != null && "READY".equals(asset.status) && asset.sha256 != null && asset.sha256.matches("[a-f0-9]{64}")
                    && Objects.equals(asset.sha256, resource.getSha256()) && asset.contentType != null
                    && asset.fileSize > 0, "模板资源不可用，请改选或清空", 409);
            return new TaskCenterModels.ReferenceFile("template-" + hash(List.of(versionId, resource.getResourceKey())).substring(0, 32),
                    "MATERIAL_TEMPLATE", String.valueOf(asset.assetId), resource.getResourceKey(), asset.originalName,
                    asset.contentType, asset.fileSize, asset.sha256);
        }).toList();
        snapshot.put("referenceFiles", files);
        spec.put("materialTemplateRef", ref);
        spec.put("materialTemplateSnapshot", snapshot);
    }
}
