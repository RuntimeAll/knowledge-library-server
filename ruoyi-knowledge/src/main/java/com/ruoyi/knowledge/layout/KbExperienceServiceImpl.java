package com.ruoyi.knowledge.layout;

import static com.ruoyi.knowledge.service.impl.KnowledgeRules.*;
import static com.ruoyi.knowledge.layout.KbExperience.ARCHIVED;

import com.alibaba.fastjson2.JSON;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.SecurityUtils;
import com.ruoyi.knowledge.mapper.KbExperienceProductBindingMapper;
import com.ruoyi.knowledge.mapper.KbLayoutMapper;
import com.ruoyi.knowledge.service.impl.KnowledgeDictionary;
import com.ruoyi.knowledge.storage.IKbAssetService;

import org.jsoup.Jsoup;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

@Service
public class KbExperienceServiceImpl implements IKbExperienceService {
    private final KbLayoutMapper mapper;
    private final IKbAssetService assets;
    private final KnowledgeDictionary dict;
    private final KbExperienceApplicabilityService applicability;
    private final KbExperienceProductBindingMapper bindings;

    public KbExperienceServiceImpl(
            KbLayoutMapper mapper, IKbAssetService assets, KnowledgeDictionary dict,
            KbExperienceApplicabilityService applicability, KbExperienceProductBindingMapper bindings) {
        this.mapper = mapper;
        this.assets = assets;
        this.dict = dict;
        this.applicability = applicability;
        this.bindings = bindings;
    }

    public List<KbExperience> list(KbExperience q) {
        return mapper.experiences(q);
    }

    public KbExperience get(Long id) {
        return found(mapper.experience(id));
    }

    private void validate(KbExperience d) {
        d.setName(text(d.getName(), "经验名称", 200));
        d.setExperienceType(choice(d.getExperienceType(), "LAYOUT", "LAYOUT", "SOURCE_TEMPLATE"));
        d.setStatus(choice(d.getStatus(), "ACTIVE", "ACTIVE", "DISABLED"));
        // Source templates have an explicit built-in type; no dictionary migration is required.
        if (!KbSourceTemplateProtocol.EXPERIENCE_TYPE.equals(d.getExperienceType())) {
            dict.validate("kb_experience_type", d.getExperienceType(), "经验类型");
        }
        dict.validate("kb_experience_status", d.getStatus(), "经验状态");
        KbLayoutProtocol.limit(d.getDescription(), 10000, "说明");
        KbLayoutProtocol.limit(d.getUsageNotes(), 20000, "使用经验");
    }

    @Transactional
    public KbExperience create(KbExperience d) {
        validate(d);
        d.setCode(KbLayoutProtocol.key(d.getCode(), 64));
        d.setId(null);
        d.setCreateBy(SecurityUtils.getUsername());
        mapper.insertExperience(d);
        return get(d.getId());
    }

    @Transactional
    public KbExperience update(KbExperience d) {
        var old = found(mapper.lockExperience(d.getId()));
        requireEditable(old);
        com.ruoyi.knowledge.service.impl.KnowledgeRules.version(
                d.getRowVersion(), old.getRowVersion());
        if (d.getCode() != null && !d.getCode().equals(old.getCode()))
            throw new ServiceException("经验code不能更换", 409);
        d.setCode(old.getCode());
        if (d.getExperienceType() == null) {
            d.setExperienceType(old.getExperienceType());
        }
        if (!Objects.equals(d.getExperienceType(), old.getExperienceType())) {
            throw new ServiceException("经验类型不能更换，请创建新经验", 409);
        }
        validate(d);
        d.setUpdateBy(SecurityUtils.getUsername());
        changed(mapper.updateExperience(d));
        return get(d.getId());
    }

    @Transactional
    public KbExperienceDeletionCheck.Result delete(Long[] ids) {
        if (ids == null || ids.length == 0 || ids.length > 100 || Arrays.stream(ids).anyMatch(id -> id == null || id <= 0))
            throw new ServiceException("请指定有效模板目录，每次最多删除100个", 400);
        var orderedIds = Arrays.stream(ids).distinct().sorted().toList();
        Map<Long, KbExperience> templates = new LinkedHashMap<>();
        Map<Long, List<KbExperienceVersion>> versions = new HashMap<>();
        for (Long id : orderedIds) {
            var template = found(mapper.lockExperience(id));
            templates.put(id, template);
            if (!ARCHIVED.equals(template.getStatus())) {
                versions.put(id, mapper.lockVersionsForDeletion(id));
            }
        }
        Map<Long, KbExperienceDeletionCheck.Mode> modes = new HashMap<>();
        for (Long id : orderedIds) {
            var template = templates.get(id);
            if (ARCHIVED.equals(template.getStatus())) {
                modes.put(id, KbExperienceDeletionCheck.Mode.ARCHIVE);
                continue;
            }
            var check = checkDeletion(id, template.getStatus());
            if (check.blocked()) {
                var summary = new StringJoiner("、");
                check.blockers().forEach(blocker -> summary.add(blocker.type().label() + " " + blocker.total() + " 条"));
                throw new ServiceException("模板 #" + id + " 无法删除，仍有" + summary, 409);
            }
            modes.put(id, check.mode());
        }
        List<String> archived = new ArrayList<>();
        List<String> deleted = new ArrayList<>();
        for (Long id : orderedIds) {
            if (modes.get(id) == KbExperienceDeletionCheck.Mode.ARCHIVE) {
                if (!ARCHIVED.equals(templates.get(id).getStatus())) {
                    changed(mapper.archiveExperience(id, SecurityUtils.getUsername()));
                }
                archived.add(id.toString());
            } else {
                bindings.deleteExclusions(id);
                versions.get(id).forEach(v -> removeVersion(v.getId(), true));
                changed(mapper.deleteExperience(id));
                deleted.add(id.toString());
            }
        }
        return new KbExperienceDeletionCheck.Result(archived, deleted);
    }

    @Transactional(readOnly = true)
    public KbExperienceDeletionCheck deletionCheck(Long id) {
        return checkDeletion(id, get(id).getStatus());
    }

    private KbExperienceDeletionCheck checkDeletion(Long id, String status) {
        Map<KbExperienceDeletionCheck.Type, List<KbExperienceDeletionCheck.Row>> byType =
                new EnumMap<>(KbExperienceDeletionCheck.Type.class);
        for (var row : bindings.deleteBlockers(id)) {
            byType.computeIfAbsent(row.type(), ignored -> new ArrayList<>()).add(row);
        }
        var references = byType.entrySet().stream().map(entry -> {
            var rows = entry.getValue();
            var points = rows.stream().map(row ->
                    new KbExperienceDeletionCheck.Reference(row.templateVersionId(), row.referenceId())).toList();
            return new KbExperienceDeletionCheck.Blocker(entry.getKey(), rows.get(0).total(), points);
        }).toList();
        var blockers = references.stream()
                .filter(ref -> ref.type() == KbExperienceDeletionCheck.Type.MANUAL_BINDING && !ARCHIVED.equals(status))
                .toList();
        var historical = references.stream().filter(ref -> !blockers.contains(ref)).toList();
        var mode = ARCHIVED.equals(status) || !historical.isEmpty()
                ? KbExperienceDeletionCheck.Mode.ARCHIVE : KbExperienceDeletionCheck.Mode.DELETE;
        if (!blockers.isEmpty()) {
            mode = KbExperienceDeletionCheck.Mode.BLOCKED;
        }
        return new KbExperienceDeletionCheck(id.toString(), mode, !blockers.isEmpty(), blockers, historical);
    }

    private KbExperience requireEditable(KbExperience experience) {
        if (ARCHIVED.equals(experience.getStatus())) {
            throw new ServiceException("模板已移出目录，仅供历史查阅", 409);
        }
        return experience;
    }

    public List<KbExperienceVersion> versions(Long id, String status) {
        var versions = mapper.versions(id, status);
        applicability.attach(versions);
        return versions;
    }

    public List<KbExperienceVersion> options() {
        var versions = mapper.options();
        applicability.attach(versions);
        return versions;
    }

    public List<KbExperienceVersion> options(String taskType, String exerciseTypeCode) {
        return applicability.options(taskType, exerciseTypeCode);
    }

    @Override
    public List<KbExperienceVersion> latest(String taskType, String exerciseTypeCode,
            String subject, String textbookVersion, String grade, String term) {
        return applicability.latest(taskType, exerciseTypeCode, null, subject, textbookVersion, grade, term);
    }

    public static KbExperienceVersion decode(KbExperienceVersion v) {
        v.setFieldSchema(JSON.parseArray(v.getFieldSchemaJson(), KbTemplateField.class));
        v.setDefaultValues(JSON.parseObject(v.getDefaultValuesJson()));
        v.setDefinition(JSON.parseObject(v.getDefinitionJson(), KbTemplateDefinition.class));
        return v;
    }

    public KbExperienceVersion version(Long id) {
        var v = decode(found(mapper.version(id)));
        v.includeV2Definition();
        v.setAssets(mapper.versionAssets(id));
        applicability.attach(List.of(v));
        return v;
    }

    public KbExperienceVersion usableVersion(Long id) {
        var v = version(id);
        if (!"PUBLISHED".equals(v.getStatus())
                || !"ACTIVE".equals(get(v.getExperienceId()).getStatus()))
            throw new ServiceException("模板未发布或已停用", 409);
        return v;
    }

    /** Shares the directory lock with binding maintenance until the calling archival transaction commits. */
    @Override
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public KbExperienceVersion usableVersionForArchive(Long catalogId, Long versionId) {
        var catalog = found(mapper.lockExperience(catalogId));
        var template = found(mapper.lockVersion(versionId));
        if (!"ACTIVE".equals(catalog.getStatus()) || !"PUBLISHED".equals(template.getStatus())
                || !Objects.equals(template.getExperienceId(), catalogId)) {
            throw new ServiceException("模板版本未发布、已停用或不属于指定目录", 409);
        }
        return version(versionId);
    }

    private void prepare(KbExperienceVersion v, KbExperience experience) {
        KbSourceTemplateProtocol.experienceType(v, experience.getExperienceType());
        boolean v2 = KbTemplateV2Contract.SCHEMA.equals(v.getSchemaVersion());
        if (v2) {
            KbLayoutProtocol.limit(v.getChangeNote(), 10000, "变更说明");
        } else {
            // Legacy reads may expose an imported v2 evidence shadow. Keep it unchanged.
            v.setV2DefinitionJson(null);
            KbLayoutProtocol.template(v);
        }
        boolean sourceTemplate = KbSourceTemplateProtocol.matches(v);
        Set<String> keys = new HashSet<>();
        Set<Long> ids = new HashSet<>();
        if (KbLayoutProtocol.list(v.getAssets()).stream().anyMatch(Objects::isNull)) {
            throw new ServiceException("模板资源不能为空", 400);
        }
        for (var a :
                KbLayoutProtocol.list(v.getAssets()).stream()
                        .sorted(
                                Comparator.comparing(
                                        KbLayoutAsset::getAssetId,
                                        Comparator.nullsFirst(Comparator.naturalOrder())))
                        .toList()) {
            if (a.getAssetId() == null) {
                throw new ServiceException("模板资源须携带资产ID", 400);
            }
            KbLayoutProtocol.key(a.getResourceKey(), 128);
            if (a.getResourceKey().matches("^(question|output|source|template):.*"))
                throw new ServiceException("模板资源不能使用系统保留前缀", 400);
            if (!keys.add(a.getResourceKey())) throw new ServiceException("模板资源标识重复", 400);
            var stored = assets.requireReady(a.getAssetId());
            if (!sourceTemplate && (stored.getContentType() == null
                    || !stored.getContentType().startsWith("image/"))) {
                throw new ServiceException("模板资源只支持图片", 400);
            }
            a.setAssetRole(sourceTemplate ? "TEMPLATE_SOURCE" : "TEMPLATE_IMAGE");
            a.setSha256(stored.getSha256());
            a.setMimeType(stored.getContentType());
            ids.add(a.getAssetId());
        }
        if (v2) {
            prepareV2(v);
            return;
        }
        if (sourceTemplate) {
            KbSourceTemplateProtocol.resources(v, keys);
        } else {
            validateNativeResources(v, keys, ids);
        }
        v.setFieldSchemaJson(KbLayoutProtocol.json(v.getFieldSchema()));
        v.setDefaultValuesJson(KbLayoutProtocol.json(v.getDefaultValues()));
        v.setDefinitionJson(KbLayoutProtocol.json(v.getDefinition()));
        v.setDefinitionHash(
                KbLayoutProtocol.hash(
                        List.of(
                                v.getFieldSchema(),
                                v.getDefaultValues(),
                                v.getDefinition(),
                                KbLayoutProtocol.list(v.getAssets()).stream()
                                        .sorted(Comparator.comparing(KbLayoutAsset::getResourceKey))
                                        .map(
                                                a ->
                                                        new ResourceIdentity(
                                                                a.getResourceKey(),
                                                                a.getAssetId(),
                                                                a.getAssetRole(),
                                                                a.getSha256()))
                                        .toList())));
    }

    private void prepareV2(KbExperienceVersion version) {
        var definition = KbTemplateV2Contract.parse(version.getV2DefinitionJson());
        KbTemplateV2Contract.verifyAssets(definition, version.getAssets());
        version.setV2DefinitionJson(definition.body().toString());
        version.setDefinitionHash(definition.definitionHash());
        // These existing columns remain valid JSON for readers of the legacy row projection.
        version.setFieldSchemaJson("[]");
        version.setDefaultValuesJson("{}");
        version.setDefinitionJson("{}");
    }

    private void validateNativeResources(KbExperienceVersion version, Set<String> keys, Set<Long> ids) {
        for (var image : Jsoup.parseBodyFragment(version.getDefinition().getHtml()).select("img")) {
            if (image.hasAttr("data-kb-resource") && !keys.contains(image.attr("data-kb-resource"))) {
                throw new ServiceException("模板缺少资源：" + image.attr("data-kb-resource"), 400);
            }
            if (image.hasAttr("data-asset-id")) {
                try {
                    if (!ids.contains(Long.valueOf(image.attr("data-asset-id")))) {
                        throw new NumberFormatException();
                    }
                } catch (NumberFormatException e) {
                    throw new ServiceException("模板图片资产未登记", 400);
                }
            }
        }
    }

    private record ResourceIdentity(
            String resourceKey, Long assetId, String assetRole, String sha256) {}

    private void saveAssets(KbExperienceVersion v) {
        mapper.deleteVersionAssets(v.getId());
        for (var a : KbLayoutProtocol.list(v.getAssets())) {
            a.setVersionId(v.getId());
            mapper.insertVersionAsset(a);
        }
    }

    @Transactional
    public KbExperienceVersion createVersion(Long id, KbExperienceVersion d) {
        var experience = requireEditable(found(mapper.lockExperience(id)));
        d.setApplicability(applicability.normalize(d.getApplicability()));
        prepare(d, experience);
        d.setId(null);
        d.setExperienceId(id);
        d.setCreateBy(SecurityUtils.getUsername());
        if (KbTemplateV2Contract.SCHEMA.equals(d.getSchemaVersion())) {
            KbExperienceVersion replay = prepareV2Creation(d);
            if (replay != null) return replay;
        } else {
            d.setVersionNo(mapper.nextVersion(id));
        }
        mapper.insertVersion(d);
        saveAssets(d);
        applicability.replaceDraft(d.getId(), d.getApplicability());
        return version(d.getId());
    }

    private KbExperienceVersion prepareV2Creation(KbExperienceVersion version) {
        String key = KbLayoutProtocol.key(version.getIdempotencyKey(), 64);
        Integer expected = version.getExpectedVersionNo();
        if (expected == null || expected < 0) {
            throw new ServiceException("TEMPLATE_VERSION_CONFLICT expectedVersionNo 须提供最新版本号", 409);
        }
        String hash = KbLayoutProtocol.hash(List.of(version.getDefinitionHash(), expected, version.getApplicability(),
                Objects.toString(version.getChangeNote(), "")));
        var old = mapper.findVersionBySaveKey(version.getExperienceId(), version.getCreateBy(), key);
        if (old != null) {
            if (!hash.equals(JSON.parseObject(old.getV2DefinitionJson()).getString("_saveRequestHash"))) {
                throw new ServiceException("TEMPLATE_VERSION_CONFLICT idempotencyKey 已用于其他模板定义", 409);
            }
            return version(old.getId());
        }
        int next = mapper.nextVersion(version.getExperienceId());
        if (next - 1 != expected) {
            throw new ServiceException("TEMPLATE_VERSION_CONFLICT expectedVersionNo 已过期", 409);
        }
        version.setVersionNo(next);
        addV2SaveIdentity(version, key, hash);
        return null;
    }

    private void addV2SaveIdentity(KbExperienceVersion version, String key, String hash) {
        if (key == null) return;
        var json = JSON.parseObject(version.getV2DefinitionJson());
        json.put("_saveKey", key);
        json.put("_saveRequestHash", hash);
        version.setV2DefinitionJson(json.toJSONString());
    }

    @Transactional
    public KbExperienceVersion updateVersion(Long id, KbExperienceVersion d) {
        var old = found(mapper.lockVersion(id));
        com.ruoyi.knowledge.service.impl.KnowledgeRules.version(
                d.getRowVersion(), old.getRowVersion());
        if (!"DRAFT".equals(old.getStatus())) throw new ServiceException("已发布模板不可修改，请创建新版本", 409);
        boolean wasV2 = KbTemplateV2Contract.SCHEMA.equals(old.getSchemaVersion());
        boolean isV2 = KbTemplateV2Contract.SCHEMA.equals(d.getSchemaVersion());
        if (wasV2 != isV2) {
            throw new ServiceException("TEMPLATE_VERSION_CONFLICT 模板协议变更须创建新版本", 409);
        }
        if (d.getApplicability() == null) {
            applicability.attach(List.of(old));
            d.setApplicability(old.getApplicability());
        }
        d.setApplicability(applicability.normalize(d.getApplicability()));
        d.setId(id);
        d.setExperienceId(old.getExperienceId());
        prepare(d, requireEditable(get(old.getExperienceId())));
        if (wasV2) {
            var saved = JSON.parseObject(old.getV2DefinitionJson());
            addV2SaveIdentity(d, saved.getString("_saveKey"), saved.getString("_saveRequestHash"));
        }
        d.setUpdateBy(SecurityUtils.getUsername());
        changed(mapper.updateVersion(d));
        saveAssets(d);
        applicability.replaceDraft(id, d.getApplicability());
        return version(id);
    }

    @Transactional
    public KbExperienceVersion publish(Long id, Long rowVersion, String actor) {
        return publish(id, rowVersion, actor, null);
    }

    @Override
    @Transactional
    public KbExperienceVersion publish(Long id, Long rowVersion, String actor, String expectedDefinitionHash) {
        var old = found(mapper.lockVersion(id));
        com.ruoyi.knowledge.service.impl.KnowledgeRules.version(rowVersion, old.getRowVersion());
        if (!"DRAFT".equals(old.getStatus())) throw new ServiceException("只能发布草稿版本", 409);
        var v = version(id);
        String storedHash = v.getDefinitionHash();
        boolean v2 = KbTemplateV2Contract.SCHEMA.equals(v.getSchemaVersion());
        if (v2 && (expectedDefinitionHash == null || !expectedDefinitionHash.equals(storedHash))) {
            throw new ServiceException("TEMPLATE_VERSION_CONFLICT expectedDefinitionHash 已过期或未提供", 409);
        }
        prepare(v, requireEditable(get(v.getExperienceId())));
        if (v2 && !Objects.equals(storedHash, v.getDefinitionHash())) {
            throw new ServiceException("TEMPLATE_VERSION_CONFLICT 草稿定义或资源摘要已变化", 409);
        }
        if (KbSourceTemplateProtocol.matches(v) && !Objects.equals(storedHash, v.getDefinitionHash())) {
            throw new ServiceException("源模板定义或资源身份已变化，请重新保存草稿", 409);
        }
        dict.validate("kb_experience_version_status", "PUBLISHED", "版本状态");
        v.setPublishBy(actor);
        changed(mapper.publishVersion(v));
        return version(id);
    }

    @Transactional
    public void deleteVersion(Long id) {
        var draft = found(mapper.lockVersion(id));
        requireDeletableDraft(draft);
        requireEditable(get(draft.getExperienceId()));
        removeVersion(id, false);
    }

    private void requireDeletableDraft(KbExperienceVersion version) {
        if (!"DRAFT".equals(version.getStatus())) {
            throw new ServiceException("已发布模板版本不可删除；可停用模板目录或创建新版本", 409);
        }
        requireUnusedVersion(version);
        unreferenced(bindings.boundVersion(version.getId()), "模板版本仍有关联成品");
    }

    private void requireUnusedVersion(KbExperienceVersion version) {
        unreferenced(mapper.versionJobs(version.getId()), "模板版本仍被生成任务引用");
        unreferenced(mapper.versionSubmissions(version.getId()), "模板版本仍被制作提交引用");
    }

    private void removeVersion(Long id, boolean directoryRemoval) {
        applicability.deleteForVersion(id);
        mapper.deleteVersionAssets(id);
        changed(directoryRemoval ? mapper.deleteUnusedDirectoryVersion(id) : mapper.deleteVersion(id));
    }
}
