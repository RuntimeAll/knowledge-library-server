package com.ruoyi.knowledge.importing;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.domain.KbQuestion;
import com.ruoyi.knowledge.importing.mapper.QuestionSharedContentMapper;
import com.ruoyi.knowledge.importing.mapper.QuestionSharedContentMapper.Chapter;
import com.ruoyi.knowledge.importing.mapper.QuestionSharedContentMapper.Goal;
import com.ruoyi.knowledge.importing.mapper.QuestionSharedContentMapper.Kp;
import com.ruoyi.knowledge.importing.mapper.QuestionSharedContentMapper.Method;
import com.ruoyi.knowledge.importing.mapper.QuestionSharedContentMapper.Option;
import com.ruoyi.knowledge.importing.mapper.QuestionSharedContentMapper.Part;
import com.ruoyi.knowledge.importing.mapper.QuestionSharedContentMapper.Revision;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** Shared content persistence. Identity, authorization and row locking belong to the caller. */
@Service
public class QuestionSharedContentService {
    private static final Pattern CODE = Pattern.compile("[A-Z][A-Z0-9_]{0,63}");
    private final QuestionSharedContentMapper mapper;

    public QuestionSharedContentService(QuestionSharedContentMapper mapper) {
        this.mapper = mapper;
    }

    public Long publicRevisionId(long questionId) {
        var head = mapper.publicHead(questionId);
        return head == null ? null : head.revisionId();
    }

    boolean publicSnapshotMatches(long questionId, String expectedHash) {
        var head = mapper.publicHead(questionId);
        return head != null && head.revisionId() != null && Objects.equals(head.contentHash(), expectedHash);
    }

    public Long personalRevisionId(long copyId) {
        var head = mapper.personalHead(copyId);
        return head == null ? null : head.revisionId();
    }

    public String personalSnapshot(long copyId) {
        var head = mapper.personalHead(copyId);
        return head == null || head.revisionId() == null ? null : mapper.revision(head.id(), head.revisionId());
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Long savePublic(long questionId, long rowVersion, ObjectNode canonical, String stemHash,
                           List<Long> assetIds, String actor) {
        return save(questionId, null, rowVersion, canonical, stemHash, assetIds, actor);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void revisePublicDifficulty(KbQuestion saved) {
        if (saved.getContentRevisionId() == null) return;
        var canonical = (ObjectNode) QuestionV2Validator.JSON.readTree(saved.getV2RecordJson());
        Long revision = save(saved.getId(), null, saved.getRowVersion(), canonical, saved.getStemHash(),
                saved.getAssetIds(), saved.getUpdateBy());
        saved.setContentRevisionId(revision);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Long savePersonal(long copyId, long rowVersion, ObjectNode canonical, String stemHash,
                             List<Long> assetIds, String actor) {
        return save(null, copyId, rowVersion, canonical, stemHash, assetIds, actor);
    }

    static ObjectNode snapshot(ObjectNode canonical) {
        ObjectNode snapshot = canonical.deepCopy();
        snapshot.remove(List.of("rowVersion", "status", "contentRevisionId"));
        return snapshot;
    }

    static String snapshotHash(ObjectNode canonical) {
        return QuestionIntakeService.fingerprint(QuestionV2Validator.JSON.writeValueAsBytes(ordered(snapshot(canonical))));
    }

    private Long save(Long publicId, Long personalId, long rowVersion, ObjectNode canonical, String stemHash,
                      List<Long> assetIds, String actor) {
        ObjectNode snapshot = snapshot(canonical);
        List<Long> assets = assetIds.stream().distinct().sorted().toList();
        String hash = snapshotHash(canonical);
        var head = publicId != null ? mapper.publicHead(publicId) : mapper.personalHead(personalId);
        if (head != null && Objects.equals(hash, head.contentHash()) && head.revisionId() != null
                && assets.equals(mapper.assets(head.id()))) {
            return head.revisionId();
        }
        if (head == null) {
            mapper.insert(publicId, personalId);
            head = publicId != null ? mapper.publicHead(publicId) : mapper.personalHead(personalId);
        }
        long contentId = head.id();
        var revision = new Revision(contentId, rowVersion, hash, stemHash, snapshot.toString(), actor);
        mapper.insertRevision(revision);
        if (!assets.isEmpty()) mapper.insertRevisionAssets(revision.id, assets);
        JsonNode metadata = canonical.path("metadata");
        replaceRelations(contentId, metadata, canonical, assets, head.revisionId() != null);
        Integer level = metadata.hasNonNull("difficultyLevel") ? metadata.path("difficultyLevel").intValue() : null;
        if (mapper.update(contentId, revision.id, hash, level,
                text(metadata, "difficultySource"), text(metadata, "contextType")) != 1) {
            throw new ServiceException("共享题元版本已变化", 409);
        }
        return revision.id;
    }

    private void replaceRelations(long id, JsonNode metadata, JsonNode canonical, List<Long> assets, boolean replace) {
        if (replace) {
            mapper.clearOptions(id);
            mapper.clearParts(id);
            mapper.clearMethods(id);
            mapper.clearKps(id);
            mapper.clearChapters(id);
            mapper.clearGoals(id);
            mapper.clearAssets(id);
        }
        List<Kp> kps = new ArrayList<>();
        Long primary = QuestionV2Validator.optionalId(metadata, "primaryKpId");
        for (JsonNode value : metadata.path("kpIds")) {
            long kpId = QuestionV2Validator.id(value, false, "kpIds");
            kps.add(new Kp(kpId, kps.size(), primary == null ? null : kpId == primary ? "PRIMARY" : "SECONDARY"));
        }
        if (!kps.isEmpty()) mapper.insertKps(id, kps);

        List<Chapter> chapters = new ArrayList<>();
        for (JsonNode value : metadata.path("chapterRefs")) {
            chapters.add(new Chapter(QuestionV2Validator.id(value.path("nodeId"), false, "chapterRefs.nodeId"),
                    chapters.size(), text(value, "role")));
        }
        if (!chapters.isEmpty()) mapper.insertChapters(id, chapters);

        List<Method> methods = new ArrayList<>();
        for (JsonNode value : metadata.path("methods")) {
            methods.add(new Method(methods.size(), text(value, "name"), text(value, "methodCode"), text(value, "role")));
        }
        if (!methods.isEmpty()) mapper.insertMethods(id, methods);

        List<Goal> goals = new ArrayList<>();
        for (JsonNode node : metadata.path("goalTypes")) {
            String value = node.asString();
            goals.add(new Goal(goals.size(), value, CODE.matcher(value).matches() ? value : null));
        }
        if (!goals.isEmpty()) mapper.insertGoals(id, goals);
        if (!assets.isEmpty()) mapper.insertAssets(id, assets);
        replaceParts(id, canonical);
    }

    private void replaceParts(long id, JsonNode canonical) {
        List<Part> parts = new ArrayList<>();
        List<Option> options = new ArrayList<>();
        appendOptions(canonical, null, options);
        for (JsonNode node : canonical.path("items")) {
            String key = text(node, "key");
            parts.add(new Part(key, parts.size(), text(node, "questionType"), text(node, "stem"),
                    text(node, "stemHtml"), text(node, "answerHtml"), text(node, "analysisHtml")));
            appendOptions(node, key, options);
        }
        if (!parts.isEmpty()) mapper.insertParts(id, parts);
        if (!options.isEmpty()) mapper.insertOptions(id, options);
    }

    private static void appendOptions(JsonNode node, String part, List<Option> options) {
        int seq = 0;
        for (JsonNode option : node.path("options")) {
            options.add(new Option(part, text(option, "key"), seq++, text(option, "text"), text(option, "html")));
        }
    }

    private static JsonNode ordered(JsonNode node) {
        if (node.isObject()) {
            var result = QuestionV2Validator.JSON.createObjectNode();
            node.propertyNames().stream().sorted().forEach(key -> result.set(key, ordered(node.get(key))));
            return result;
        }
        if (node.isArray()) {
            var result = QuestionV2Validator.JSON.createArrayNode();
            node.forEach(child -> result.add(ordered(child)));
            return result;
        }
        return node;
    }

    private static String text(JsonNode node, String name) {
        return node.hasNonNull(name) ? node.path(name).asString() : null;
    }
}
