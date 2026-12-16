package com.ruoyi.knowledge.layout;

import static com.ruoyi.knowledge.service.impl.KnowledgeRules.found;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.mapper.KbExperienceApplicabilityMapper;
import com.ruoyi.knowledge.mapper.KbLayoutMapper;
import com.ruoyi.knowledge.service.impl.TextbookOptions;
import com.ruoyi.knowledge.taskcenter.TaskCenterCatalog;
import org.springframework.beans.factory.annotation.Autowired;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/** Version-level compatibility, separate from the unchanged layout-definition hash. */
@Service
public class KbExperienceApplicabilityService {
    private final KbExperienceApplicabilityMapper mapper;
    private final KbLayoutMapper layouts;
    private final TaskCenterCatalog catalog;

    public KbExperienceApplicabilityService(KbExperienceApplicabilityMapper mapper, KbLayoutMapper layouts) {
        this(mapper, layouts, new TaskCenterCatalog());
    }

    @Autowired
    public KbExperienceApplicabilityService(KbExperienceApplicabilityMapper mapper, KbLayoutMapper layouts, TaskCenterCatalog catalog) {
        this.mapper = mapper;
        this.layouts = layouts;
        this.catalog = catalog;
    }

    public List<KbExperienceApplicability> normalize(List<KbExperienceApplicability> input) {
        if (input == null) {
            return List.of();
        }
        if (input.size() > 100) {
            throw new ServiceException("模板最多配置100种适用组合", 400);
        }
        var normalized = new ArrayList<KbExperienceApplicability>();
        var seen = new HashSet<String>();
        for (var item : input) {
            if (item == null) {
                throw new ServiceException("模板适用组合不能为空", 400);
            }
            validatePair(item.getTaskType(), item.getExerciseTypeCode());
            String key = item.getTaskType() + ":" + item.getExerciseTypeCode();
            if (!seen.add(key)) {
                throw new ServiceException("模板适用组合重复", 400);
            }
            normalized.add(new KbExperienceApplicability(item.getTaskType(), item.getExerciseTypeCode()));
        }
        normalized.sort(Comparator.comparing(KbExperienceApplicability::getTaskType)
                .thenComparing(KbExperienceApplicability::getExerciseTypeCode));
        return normalized;
    }

    private void validatePair(String taskType, String exerciseTypeCode) {
        if (!catalog.registered(taskType)) {
            throw new ServiceException("资料处理类型不支持", 400);
        }
        if (exerciseTypeCode == null || !exerciseTypeCode.matches("[A-Z][A-Z0-9_]{0,63}")) {
            throw new ServiceException("练习类型代码格式不正确", 400);
        }
    }

    public void attach(List<KbExperienceVersion> versions) {
        if (versions.isEmpty()) {
            return;
        }
        var ids = versions.stream().map(KbExperienceVersion::getId).distinct().toList();
        Map<Long, List<KbExperienceApplicability>> grouped = new HashMap<>();
        for (var row : mapper.listForVersions(ids)) {
            grouped.computeIfAbsent(row.getVersionId(), ignored -> new ArrayList<>()).add(row);
        }
        for (var version : versions) {
            var values = normalize(grouped.get(version.getId()));
            version.setApplicability(values);
            version.setApplicabilityHash(hash(values));
        }
    }

    public static String hash(List<KbExperienceApplicability> values) {
        return KbLayoutProtocol.hash(values.stream()
                .map(value -> List.of(value.getTaskType(), value.getExerciseTypeCode())).toList());
    }

    /** Caller owns the locked DRAFT version and its surrounding write transaction. */
    void replaceDraft(Long versionId, List<KbExperienceApplicability> input) {
        var values = normalize(input);
        mapper.deleteForVersion(versionId);
        for (var value : values) {
            value.setVersionId(versionId);
            mapper.insert(value);
        }
    }

    void deleteForVersion(Long versionId) { mapper.deleteForVersion(versionId); }

    public List<KbExperienceVersion> options(String taskType, String exerciseTypeCode) {
        validatePair(taskType, exerciseTypeCode);
        var versions = mapper.options(taskType, exerciseTypeCode);
        attach(versions);
        return versions;
    }

    public List<KbExperienceVersion> latest(String taskType, String exerciseTypeCode,
            Long experienceId, String subject, String textbookVersion, String grade, String term) {
        validatePair(taskType, exerciseTypeCode);
        if (subject != null && !List.of("MATH", "SCIENCE").contains(subject)) {
            throw new ServiceException("学科无效", 400);
        }
        String normalized = TextbookOptions.normalizeVersion(textbookVersion);
        TextbookOptions.validate(grade, term);
        var versions = mapper.latest(new KbExperienceApplicabilityMapper.Latest(taskType, exerciseTypeCode,
                experienceId, subject, normalized, grade, term));
        attach(versions);
        return versions;
    }

    public KbExperienceVersion requireLatest(String taskType, String exerciseTypeCode,
            Long experienceId, String subject, String textbookVersion, String grade, String term) {
        // Task Center commits its frozen JSON in the same transaction as this lock.
        var lockedCatalog = found(layouts.lockExperience(experienceId));
        if (!"ACTIVE".equals(lockedCatalog.getStatus()))
            throw new ServiceException("模板已停用，请改选或清空", 409);
        var versions = latest(taskType, exerciseTypeCode, experienceId, subject, textbookVersion, grade, term);
        if (versions.isEmpty()) { throw new ServiceException("模板已停用或没有适用发布版，请改选或清空", 409); }
        return requireApplicable(versions.get(0).getId(), taskType, exerciseTypeCode);
    }

    public KbExperienceVersion requireApplicable(Long versionId, String taskType, String exerciseTypeCode) {
        validatePair(taskType, exerciseTypeCode);
        var candidate = found(layouts.version(versionId));
        // Both client submission paths use this check inside the transaction that persists the template reference.
        var experience = found(layouts.lockExperience(candidate.getExperienceId()));
        var version = KbExperienceServiceImpl.decode(found(layouts.lockVersion(versionId)));
        if (!"PUBLISHED".equals(version.getStatus()) || !"ACTIVE".equals(experience.getStatus())) {
            throw new ServiceException("模板未发布或已停用", 409);
        }
        attach(List.of(version));
        if (version.getApplicability().stream().noneMatch(value -> taskType.equals(value.getTaskType())
                && exerciseTypeCode.equals(value.getExerciseTypeCode()))) {
            throw new ServiceException("模板版本不适用于本次任务和练习类型", 409);
        }
        version.setAssets(layouts.versionAssets(versionId));
        return version;
    }
}
