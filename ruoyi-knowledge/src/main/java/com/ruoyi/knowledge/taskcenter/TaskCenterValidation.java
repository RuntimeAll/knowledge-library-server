package com.ruoyi.knowledge.taskcenter;

import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.taskcenter.mapper.TaskCenterMapper;
import com.ruoyi.knowledge.productlibrary.mapper.ProductLibraryMapper;
import com.ruoyi.knowledge.mapper.KbLayoutMapper;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.check;

/** Transport/ownership/hash checks only. Teaching readiness and template selection stay on the Mac. */
@Service
@ConditionalOnProperty(prefix="knowledge.task-center", name="enabled", havingValue="true")
public class TaskCenterValidation {
    private final TaskCenterMapper mapper;
    private final TaskCenterCatalog catalog;
    private final ProductLibraryMapper library;
    private final KbLayoutMapper layouts;
    private TaskCenterTemplateSelection templates;
    private TaskCenterVariantSelection variantSelection;
    public TaskCenterValidation(TaskCenterMapper mapper, TaskCenterCatalog catalog,
            ProductLibraryMapper library, KbLayoutMapper layouts) {
        this.mapper = mapper; this.catalog = catalog; this.library = library; this.layouts = layouts;
    }
    @org.springframework.beans.factory.annotation.Autowired
    void templateSelection(TaskCenterTemplateSelection value) { templates = value; }
    @org.springframework.beans.factory.annotation.Autowired
    void variantSelection(TaskCenterVariantSelection value) { variantSelection = value; }

    public JSONObject spec(TaskCenterModels.Spec spec, String owner) {
        return validateSpec(spec, owner, true, false);
    }
    public TaskCenterModels.Spec publish(TaskCenterModels.Spec spec, String owner) {
        return publish(spec, owner, false);
    }
    public TaskCenterModels.Spec publish(TaskCenterModels.Spec spec, String owner, boolean productReference) {
        var raw = spec == null ? null : spec.raw();
        boolean modern = raw != null && (raw.getString("configSchemaVersion") != null || raw.containsKey("materialTemplateSelection"));
        var compatibility = modern ? catalog.compatibility(spec.taskType(), owner) : null;
        var input = validateSpec(spec, owner, true, compatibility != null);
        if (input.containsKey("verifiedSourceGuidance")) {
            // Reserved for the exact operator recovery; editable user specs cannot carry it into a new round.
            input = new JSONObject(input);
            input.remove("verifiedSourceGuidance");
            spec = TaskCenterModels.Spec.fromJson(input);
        }
        check(!input.containsKey("productionCapabilityRef") && !input.containsKey("materialTemplateSnapshot")
                && !input.containsKey("referenceProductSnapshot"), "不得提交服务器生成的制作快照", 400);
        check(productReference || input.get("referenceProduct") == null, "请选择成品版本制作入口", 400);
        boolean selectsTemplate = input.containsKey("materialTemplateSelection");
        if (selectsTemplate) {
            check(spec.layoutVersionId() == null && input.get("materialTemplateRef") == null,
                    "不能同时选择逻辑模板和历史模板版本", 400);
        }
        if (!modern) { return spec; }
        check(selectsTemplate || compatibility != null, "请明确选择资料模板或按默认制作", 400);
        Long templateId = TaskCenterTemplateSelection.logicalId(input.get("materialTemplateSelection"));
        var frozen = new JSONObject(input);
        TaskCenterModels.ProductionCapability capability = null;
        if (compatibility != null) {
            // Explicit approved question selections remain verified; ordinary input does not need one.
            if (TaskCenterVariantSelection.present(spec)) {
                check(variantSelection != null, "母题核对服务不可用", 503);
                variantSelection.verify(spec);
            }
            capability = applicableSpecialization(spec, owner);
            if (capability == null) {
                TaskCenterCompatibility.verifyPublish(spec, productReference);
                capability = compatibility;
            }
        } else if (input.getString("configSchemaVersion") != null) {
            capability = catalog.freeze(spec);
            verifySpecialized(spec, owner, capability);
        }
        boolean usesCompatibility = capability != null && TaskCenterCompatibility.MAPPING.equals(capability.mappingId());
        if (templateId != null) {
            check(templates != null && (usesCompatibility || spec.parameters().getString("exerciseTypeCode") != null),
                    "缺少适用模板所需的练习类型", 400);
            templates.freeze(frozen, spec, templateId, usesCompatibility);
        }
        if (capability != null) { frozen.put("productionCapabilityRef", capability); }
        return TaskCenterModels.Spec.fromJson(frozen);
    }

    private TaskCenterModels.ProductionCapability applicableSpecialization(TaskCenterModels.Spec spec, String owner) {
        if (spec.raw().getString("configSchemaVersion") == null || spec.raw().get("referenceProduct") != null) { return null; }
        var capability = catalog.specialized(spec);
        if (capability == null || "VARIANT".equals(spec.taskType()) && capability.mappingId().startsWith("prd102-variant-")
                && !TaskCenterVariantSelection.present(spec)) { return null; }
        try {
            validateSpec(spec, owner, true, false);
            if ("GRADING".equals(spec.taskType()) && !matchesGradingSource(spec)) { return null; }
            if (TaskCenterScienceVariant.MAPPING.equals(capability.mappingId())) {
                TaskCenterScienceVariant.verifyPublish(spec, owner, mapper);
            }
            return capability;
        } catch (ServiceException mismatch) {
            // The base validation already enforced owner/READY on all uploaded references.
            // A specialized recipe's source or configuration limits can fall back to the ordinary Mac.
            if (List.of(400, 403, 409, 422).contains(mismatch.getCode())) { return null; }
            throw mismatch;
        }
    }

    private boolean matchesGradingSource(TaskCenterModels.Spec spec) {
        var attachments = spec.attachments();
        if (attachments == null || attachments.isEmpty()) { return false; }
        var assets = mapper.assets(attachments.stream().map(ref -> TaskCenterJson.number(ref.assetId())).toList());
        if (assets.size() != attachments.size()) { return false; }
        return "SCIENCE".equals(spec.parameters().getString("subject"))
                ? assets.size() == 1 && "application/pdf".equals(assets.get(0).contentType)
                : assets.stream().allMatch(asset -> asset.contentType != null && List.of("image/png", "image/jpeg", "image/webp").contains(asset.contentType));
    }

    private void verifySpecialized(TaskCenterModels.Spec spec, String owner, TaskCenterModels.ProductionCapability capability) {
        if (TaskCenterScienceVariant.MAPPING.equals(capability.mappingId())) {
            TaskCenterScienceVariant.verifyPublish(spec, owner, mapper);
        } else if ("VARIANT".equals(spec.taskType()) && capability.mappingId().startsWith("prd102-variant-")) {
            check(variantSelection != null, "母题核对服务不可用", 503);
            variantSelection.verify(spec);
        }
    }

    /** A draft suggestion preserves omitted quantities for the user to confirm; it is not an executable task. */
    public JSONObject proposal(TaskCenterModels.Spec spec, String owner) {
        return validateSpec(spec, owner, false, spec != null && catalog.compatibility(spec.taskType(), owner) != null);
    }
    private JSONObject validateSpec(TaskCenterModels.Spec spec, String owner, boolean quantitiesRequired, boolean compatibility) {
        check(spec != null && spec.raw() != null, "缺少完整规格", 400);
        check(spec.type() != null && List.of("skill", "adhoc").contains(spec.type()), "规格类型无效", 400);
        check(spec.taskType() != null && spec.taskType().matches("[A-Z][A-Z0-9_]{0,31}"), "资料处理类型无效", 400);
        check(spec.parameters() != null, "缺少参数对象", 400);
        check(spec.title() == null || spec.title().length() <= 80, "名称最多80字", 400);
        check(spec.requirements() == null || spec.requirements().length() <= 4000, "要求过长", 400);
        if ("skill".equals(spec.type())) {
            check(spec.skillRef() != null, "缺少功能登记引用", 400);
            var registered = catalog.schema(spec.skillRef().skillId(), spec.skillRef().skillVersion()).skill();
            check(registered.taskType().equals(spec.taskType()), "功能与资料处理类型不符", 400);
        } else { check(catalog.registered(spec.taskType()) && spec.skillRef() == null, "临时规格须保留实际业务分类且不伪造Skill引用", 400); }
        boolean registeredSchema = catalog.validateParameters(spec.taskType(), spec.raw().getString("configSchemaVersion"),
                spec.parameters(), quantitiesRequired && !compatibility);
        var outputs = spec.deliverables();
        check(outputs != null && !outputs.isEmpty() && outputs.size() <= 200, "请明确交付物", 400);
        var outputKeys = new HashSet<String>();
        for (var output : outputs) {
            check(output.key() != null && outputKeys.add(output.key()), "交付物标识重复或缺失", 400);
            check(output.kind() != null && output.role() != null && output.format() != null, "交付物定义不完整", 400);
        }
        for (var output : outputs) { check(output.answerFor() == null || outputKeys.contains(output.answerFor()), "配套交付物引用无效", 400); }
        var attachments = spec.attachments() == null ? List.<TaskCenterModels.InputAsset>of() : spec.attachments();
        check(attachments.size() <= 100, "附件最多100项", 400);
        var ids = new java.util.ArrayList<Long>();
        for (int i = 0; i < attachments.size(); i++) {
            var file = attachments.get(i); check(file.order() == i + 1, "附件顺序无效", 400);
            long id = TaskCenterJson.number(file.assetId()); check(id > 0 && !ids.contains(id), "附件ID无效或重复", 400); ids.add(id);
        }
        if (!ids.isEmpty()) {
            var assets = mapper.assets(ids); check(assets.size() == ids.size(), "附件不存在", 404);
            check(assets.stream().allMatch(a -> "READY".equals(a.status) && owner.equals(a.createBy)), "附件未就绪或不属于本人", 403);
            if (!compatibility && !"ADHOC".equals(spec.taskType())) { check(assets.stream().allMatch(a -> "application/pdf".equals(a.contentType) || a.contentType != null && a.contentType.startsWith("image/")), "本功能仅接PDF或图片", 400); }
        }
        boolean variantParents = TaskCenterVariantSelection.present(spec);
        if (!compatibility && (List.of("VARIANT", "INTAKE", "ERROR_COLLECTION").contains(spec.taskType())
                || registeredSchema && "GRADING".equals(spec.taskType()))) {
            check(!ids.isEmpty() || variantParents || "VARIANT".equals(spec.taskType()) && spec.raw().get("referenceProduct") != null,
                    "本功能需参考原件", 400);
        }
        if ("PRACTICE".equals(spec.taskType())) {
            check(compatibility || !ids.isEmpty() || spec.requirements() != null && !spec.requirements().isBlank(), "请填写要求或上传原件", 400);
            Integer count = quantity(spec.parameters(), "exerciseCount", 1, 100, quantitiesRequired && !compatibility);
            Integer questions = quantity(spec.parameters(), "questionsPerExercise", 1, 100, quantitiesRequired && !compatibility);
            check(count == null || questions == null || count * questions <= 500, "首期整册最多500条题目记录", 400);
        }
        if ("VARIANT".equals(spec.taskType())) {
            Integer original = quantity(spec.parameters(), "originalCount", 0, 20, quantitiesRequired && !compatibility);
            Integer variant = quantity(spec.parameters(), "variantCount", 0, 20, quantitiesRequired && !compatibility);
            Integer extension = quantity(spec.parameters(), "extensionCount", 0, 20, quantitiesRequired && !compatibility);
            int sum = (original == null ? 0 : original) + (variant == null ? 0 : variant) + (extension == null ? 0 : extension);
            boolean complete = original != null && variant != null && extension != null;
            check(sum <= 50 && (!complete || sum >= 1), "每母题题量须为1至50", 400);
        }
        Object template = spec.taskTemplateRef();
        check(template == null || "auto".equals(template) || template instanceof JSONObject, "资料模板引用格式无效", 400);
        validateLayoutTemplate(spec.layoutVersionId());
        TaskCenterJson.canonical(spec.raw());
        return spec.raw();
    }
    private void validateLayoutTemplate(String versionId) {
        if (versionId == null) {
            return;
        }
        var version = layouts.version(TaskCenterJson.number(versionId));
        check(version != null && "kb-layout-template/v1".equals(version.getSchemaVersion()),
                "源模板请取源复用，当前任务排版只接原生", 400);
    }
    private Integer quantity(JSONObject parameters, String key, int low, int high, boolean required) {
        if (!required && !parameters.containsKey(key)) { return null; }
        Integer number = parameters.getInteger(key);
        check(number != null && number >= low && number <= high, "本类型数量超出范围", 400);
        return number;
    }
    public void resolved(TaskCenterRows.Execution execution, JSONObject snapshot, String hash, JSONObject envelope) {
        check(snapshot != null && hash != null && hash.equals(TaskCenterJson.hash(snapshot)), "解析输入哈希不符", 422);
        check(TaskCenterJson.canonical(envelope).equals(TaskCenterJson.canonical(snapshot.get("inputEnvelope"))), "解析输入改变了冻结规格", 422);
        check(snapshot.getJSONObject("resolvedSpec") != null && snapshot.getJSONObject("handlerRef") != null, "解析输入不完整", 422);
        var capability = envelope.getJSONObject("spec").getJSONObject("productionCapabilityRef");
        if (capability != null) {
            var runtime = snapshot.getJSONObject("agentRuntime");
            check(runtime != null && TaskCenterJson.canonical(capability).equals(TaskCenterJson.canonical(runtime.get("productionCapabilityRef"))),
                    "执行解析未匹配发布时冻结的制作能力", 422);
        }
        var resolution = snapshot.getJSONObject("templateResolution");
        check(resolution != null && resolution.getString("resolution") != null && List.of("matched", "generic").contains(resolution.getString("resolution")), "模板解析回执缺失", 422);
        check(!"generic".equals(resolution.getString("resolution")) || resolution.get("template") == null, "通用解析不能伪造模板", 422);
        check(!"matched".equals(resolution.getString("resolution")) || resolution.getJSONObject("template") != null, "命中模板必须固定版本", 422);
        check(execution.resolvedInputHash == null || execution.resolvedInputHash.equals(hash), "本代次解析输入已经冻结", 409);
    }
    private void groups(TaskCenterRows.Work task, List<TaskCenterModels.ManifestFile> files, TaskCenterModels.KnowledgeReceipt receipt) {
        boolean teaching = List.of("PRACTICE", "VARIANT", "INTAKE", "ERROR_COLLECTION").contains(task.taskType)
                || files.stream().anyMatch(f -> List.of("STUDENT", "TEACHER", "ANSWER").contains(f.role()));
        boolean declared = receipt.productWorkId() != null || receipt.productVersionId() != null;
        if (!declared && !(teaching && !files.isEmpty())) { return; }
        check(receipt.productWorkId() != null && receipt.productVersionId() != null, "教学文件必须归属真实成品组与版本", 422);
        var group = library.work(receipt.productWorkId()); var version = library.version(receipt.productVersionId());
        check(group != null && version != null && receipt.productWorkId().equals(version.workId)
                && task.ownerUsername.equals(group.createBy) && task.ownerUsername.equals(version.createBy), "成品组或版本不存在、归属不符", 422);
        var members = library.members(List.of(version.id));
        for (var file : files) {
            if (teaching) { check(file.productId() != null, "教学文件必须引用真实成品", 422); }
            if (file.productId() == null) { continue; }
            var member = members.stream().filter(m -> m.productId == TaskCenterJson.number(file.productId())).findFirst().orElse(null);
            check(member != null && member.assetId == TaskCenterJson.number(file.assetId()) && "READY".equals(member.assetStatus), "文件成品不属于声明的组版本或资产", 422);
            boolean answer = List.of("TEACHER", "ANSWER").contains(file.role());
            check(!"STUDENT".equals(file.role()) || !List.of("ANSWER_INLINE", "ANSWER_ONLY").contains(member.role), "学生文件不能指答案成员", 422);
            if (answer) {
                var original = files.stream().filter(f -> f.fileId().equals(file.answerForFileId())).findFirst().orElse(null);
                var main = original == null || original.productId() == null ? null : members.stream().filter(m -> m.productId == TaskCenterJson.number(original.productId())).findFirst().orElse(null);
                check(main != null && List.of("ANSWER_INLINE", "ANSWER_ONLY").contains(member.role)
                        && main.id.equals(member.answerForId), "答案文件与成品组原题成员的关系不符", 422);
            }
        }
    }
    public List<TaskCenterModels.ManifestFile> manifest(TaskCenterRows.Work work, TaskCenterRows.Execution execution,
            TaskCenterModels.Manifest manifest, String hash) {
        check(manifest != null && "task-manifest/v1".equals(manifest.schemaVersion()), "清单版本无效", 422);
        check(hash != null && hash.equals(TaskCenterJson.hash(manifest.raw())), "清单哈希不符", 422);
        check(manifest.selfCheck() != null && manifest.selfCheck().status() != null && List.of("PASSED", "FAILED", "NOT_CHECKED").contains(manifest.selfCheck().status()), "缺少真实自检结果", 422);
        check(!"NOT_CHECKED".equals(manifest.selfCheck().status()) || manifest.selfCheck().reason() != null && !manifest.selfCheck().reason().isBlank(), "未检查需说明原因", 422);
        check(manifest.templateResolution() != null && execution.resolutionJson != null
                && TaskCenterJson.canonical(manifest.raw().get("templateResolution")).equals(TaskCenterJson.canonical(TaskCenterJson.object(execution.resolutionJson))), "模板解析回执与已冻结事实不符", 422);
        var files = manifest.files() == null ? List.<TaskCenterModels.ManifestFile>of() : manifest.files();
        check(files.size() <= 200 && manifest.knowledgeReceipt() != null, "成品清单不完整", 422);
        var resolvedSpec = TaskCenterScienceVariant.resolvedSpec(execution);
        boolean privateScienceVariant = TaskCenterScienceVariant.enabled(work, resolvedSpec);
        boolean compatibility = TaskCenterCompatibility.enabled(work, resolvedSpec);
        boolean privateResult = compatibility || privateScienceVariant || TaskCenterGradingAssets.enabled(work, execution);
        if (privateResult) { TaskCenterGradingAssets.checkReceipt(manifest.knowledgeReceipt()); }
        var keys = new HashSet<String>(); var ids = new java.util.ArrayList<Long>(); var products = new java.util.ArrayList<Long>();
        for (int i = 0; i < files.size(); i++) {
            var file = files.get(i); check(file.fileId() != null && file.fileId().matches("[A-Za-z0-9_-]{1,36}") && keys.add(file.fileId()) && file.order() == i + 1, "文件标识或顺序无效", 422);
            check(file.name() != null && !file.name().isBlank() && file.name().length() <= 500 && !file.name().contains("\n") && !file.name().contains("\r"), "文件名称无效", 422);
            check(file.role() != null && file.role().length() <= 32 && file.contentType() != null, "文件用途或类型无效", 422);
            ids.add(TaskCenterJson.number(file.assetId())); if (file.productId() != null) { products.add(TaskCenterJson.number(file.productId())); }
        }
        for (var file : files) {
            check(file.answerForFileId() == null || keys.contains(file.answerForFileId()) && !file.fileId().equals(file.answerForFileId()), "答案配套引用无效", 422);
            check(!List.of("TEACHER", "ANSWER").contains(file.role()) || file.answerForFileId() != null, "答案需归属原题文件", 422);
        }
        if (!ids.isEmpty()) {
            var assets = mapper.assets(ids.stream().distinct().toList());
            for (var file : files) {
                var asset = assets.stream().filter(a -> a.assetId == TaskCenterJson.number(file.assetId())).findFirst().orElse(null);
                check(asset != null && "READY".equals(asset.status) && work.ownerUsername.equals(asset.createBy), "文件资产未就绪或归属不符", 422);
                check(Objects.equals(file.sha256(), asset.sha256) && file.size() == asset.fileSize && file.contentType().equals(asset.contentType), "文件字节事实不符", 422);
                if (privateResult) { TaskCenterGradingAssets.checkFile(execution.id, file, asset); }
            }
        }
        if (!products.isEmpty()) {
            var records = mapper.products(products.stream().distinct().toList());
            for (var file : files) { if (file.productId() != null) {
                check(records.stream().anyMatch(p -> p.id == TaskCenterJson.number(file.productId()) && p.assetId == TaskCenterJson.number(file.assetId()) && work.ownerUsername.equals(p.createBy)), "成品引用与文件不符", 422);
            } }
        }
        var knowledge = manifest.knowledgeReceipt();
        if (compatibility) { TaskCenterCompatibility.verifyResult(work, execution, resolvedSpec, manifest, files, mapper); }
        else if (privateScienceVariant) { TaskCenterScienceVariant.verifyResult(work, execution, manifest, files, mapper); }
        else { groups(work, files, knowledge); }
        if (knowledge.questionIds() != null && !knowledge.questionIds().isEmpty()) { check(knowledge.questionIds().size() <= 1000 && mapper.countQuestion(knowledge.questionIds().stream().map(TaskCenterJson::number).distinct().toList()) == knowledge.questionIds().stream().distinct().count(), "题目引用不存在", 422); }
        if (knowledge.sourceIds() != null && !knowledge.sourceIds().isEmpty()) { check(knowledge.sourceIds().size() <= 100 && mapper.countSource(knowledge.sourceIds().stream().map(TaskCenterJson::number).distinct().toList()) == knowledge.sourceIds().stream().distinct().count(), "来源引用不存在", 422); }
        check(!files.isEmpty() || knowledge.structuredContent() != null && !knowledge.structuredContent().isEmpty()
                || knowledge.questionIds() != null && !knowledge.questionIds().isEmpty()
                || knowledge.sourceIds() != null && !knowledge.sourceIds().isEmpty(), "缺少真实交付物", 422);
        return files;
    }
}
