package com.ruoyi.knowledge.clienttask;

import com.ruoyi.knowledge.clienttask.mapper.ClientTaskMapper;

import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.knowledge.layout.KbExperienceApplicabilityService;
import java.util.HashSet;
import java.util.List;
import org.springframework.stereotype.Component;
import static com.ruoyi.knowledge.clienttask.ClientTaskSupport.check;
import static com.ruoyi.knowledge.clienttask.ClientTaskSupport.numeric;

/** Validates user input and freezes server-read template facts; no task scheduling here. */
@Component
public class ClientTaskInputValidator {
    private final ClientTaskMapper mapper;
    private final KbExperienceApplicabilityService templates;
    public ClientTaskInputValidator(ClientTaskMapper mapper, KbExperienceApplicabilityService templates) {
        this.mapper = mapper; this.templates = templates;
    }
    public String validate(ClientTaskModels.Config input, String owner) {
        check(input != null && "client-make/v1".equals(input.schemaVersion()), "配置版本不支持", 400);
        check(List.of("PRACTICE", "VARIANT", "INTAKE", "ERROR_COLLECTION").contains(input.mode()), "资料处理类型不支持", 400);
        check(input.modeOptions() != null, "缺少本类型配置", 400);
        check(input.title() == null || input.title().length() <= 80, "名称最多80字", 400);
        check(input.requirements() == null || input.requirements().length() <= 4000, "制作要求过长", 400);
        check(List.of("MATH", "SCIENCE").contains(input.subject()), "请选择学科", 400);
        check(input.exerciseTypeCode() != null && input.exerciseTypeCode().matches("[A-Z][A-Z0-9_]{0,63}"), "练习类型无效", 400);
        var files = input.attachments() == null ? List.<ClientTaskModels.Attachment>of() : input.attachments();
        check(files.size() <= 100, "附件最多100项", 400);
        if (!input.mode().equals("PRACTICE")) { check(!files.isEmpty(), "本类型请先上传参考资料", 400); }
        else { check(!files.isEmpty() || input.requirements() != null && !input.requirements().isBlank(), "请填写要求或上传资料", 400); }
        validateOptions(input);
        validateAssets(files, owner);
        return freezeTemplate(input);
    }
    private void validateOptions(ClientTaskModels.Config config) {
        var o = config.modeOptions();
        boolean practice = config.mode().equals("PRACTICE"), variant = config.mode().equals("VARIANT");
        if (practice) {
            bounded(o.questionsPerCopy(), 1, 100); bounded(o.copyCount(), 1, 100);
            check(o.questionsPerCopy() * o.copyCount() <= 500, "首期整册总题量最多500题", 400);
        } else { check(o.questionsPerCopy() == null && o.copyCount() == null, "本类型不支持专项数量", 400); }
        if (variant) {
            bounded(o.originalCount(), 0, 20); bounded(o.variantCount(), 0, 20); bounded(o.extensionCount(), 0, 20);
            int sum = o.originalCount() + o.variantCount() + o.extensionCount();
            check(sum >= 1 && sum <= 50, "每母题题量须为1至50", 400);
        } else { check(o.originalCount() == null && o.variantCount() == null && o.extensionCount() == null, "本类型不支持变式配比", 400); }
        check(config.mode().equals("ERROR_COLLECTION") || o.studentLabel() == null, "本类型不支持错题学生标识", 400);
    }
    private void validateAssets(List<ClientTaskModels.Attachment> files, String owner) {
        if (files.isEmpty()) { return; }
        var ids = files.stream().map(item -> numeric(item.assetId())).toList();
        check(new HashSet<>(ids).size() == ids.size(), "附件不能重复", 400);
        for (int i = 0; i < files.size(); i++) { check(files.get(i).order() == i + 1, "附件顺序无效", 400); }
        var assets = mapper.assets(ids);
        check(assets.size() == ids.size(), "附件不存在", 400);
        check(assets.stream().allMatch(a -> "READY".equals(a.status) && owner.equals(a.createBy)), "附件未就绪或不属于本人", 403);
        check(assets.stream().allMatch(a -> "application/pdf".equals(a.contentType) || a.contentType.startsWith("image/")), "只支持PDF和图片", 400);
    }
    private String freezeTemplate(ClientTaskModels.Config config) {
        var result = new JSONObject();
        if (config.templates() == null) { return result.toJSONString(); }
        check(config.templates().taskRuleVersionId() == null, "任务规则模板能力尚未启用", 400);
        if (config.templates().layoutVersionId() != null) {
            check(!"INTAKE".equals(config.mode()), "题目录入不使用资料模板", 400);
            var version = templates.requireApplicable(numeric(config.templates().layoutVersionId()), config.mode(), config.exerciseTypeCode());
            check("kb-layout-template/v1".equals(version.getSchemaVersion()),
                    "源模板请取源复用，当前任务排版只接原生", 400);
            result.put("layoutVersionId", String.valueOf(version.getId()));
            result.put("definitionHash", version.getDefinitionHash());
            result.put("applicabilityHash", version.getApplicabilityHash());
        }
        return result.toJSONString();
    }
    private static void bounded(Integer value, int min, int max) {
        check(value != null && value >= min && value <= max, "数量配置超出本类型范围", 400);
    }
}
