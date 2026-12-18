package com.ruoyi.knowledge.importing;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.domain.KbOccurrence;
import com.ruoyi.knowledge.domain.KbQuestion;
import com.ruoyi.knowledge.html.KbHtmlCodec;
import com.ruoyi.knowledge.importing.domain.KbImportBatch;
import com.ruoyi.knowledge.importing.domain.KbImportIdentity;
import com.ruoyi.knowledge.importing.domain.KbImportItem;
import com.ruoyi.knowledge.importing.mapper.KbImportMapper;
import com.ruoyi.knowledge.importing.mapper.QuestionV2Mapper;
import com.ruoyi.knowledge.service.IKbQuestionService;
import com.ruoyi.knowledge.service.IKbSourceService;
import com.ruoyi.knowledge.storage.IKbAssetService;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** Commits the typed question, its original occurrence and the receipt in one item transaction. */
@Service
public class QuestionV2Writer {
    private final KbImportMapper batches;
    private final QuestionV2Mapper persistence;
    private final IKbQuestionService questions;
    private final IKbSourceService sources;
    private final QuestionV2IntakeContent content;
    private final KbHtmlCodec html;
    private final QuestionSharedContentService shared;

    public QuestionV2Writer(KbImportMapper batches, QuestionV2Mapper persistence, IKbQuestionService questions,
                            IKbSourceService sources, IKbAssetService assets, KbHtmlCodec html,
                            QuestionSharedContentService shared) {
        this.batches = batches;
        this.persistence = persistence;
        this.questions = questions;
        this.sources = sources;
        this.content = new QuestionV2IntakeContent(assets, html);
        this.html = html;
        this.shared = shared;
    }

    void validateBatch(QuestionV2Validator.Input input, Long sourceId, String instance) {
        JsonNode request = input.request();
        if (request.has("origin") && !Objects.equals(instance, request.path("origin").asString()))
            throw new ServiceException("录题 request.origin 与当前开发库不符", 409);
        if (sourceId != null && "EXAM".equals(sources.get(sourceId).getSourceKind())) {
            for (JsonNode record : request.path("records")) {
                if ("create".equals(record.path("intent").asString())
                        && !input.evidence().get(record.path("clientKey").asString()).has("examOccurrence")) {
                    throw new ServiceException(record.path("clientKey").asString() + " 真题须提供原卷题号或页码", 400);
                }
            }
        }
    }

    @com.ruoyi.knowledge.review.KbQualityWrite(dependency = "NONE")
    @Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
    public KbImportItem write(KbImportBatch batch, int index, JsonNode record, JsonNode evidence,
                              Map<String, Long> resources) {
        if (batches.lockOwnedBatch(batch.getBatchId(), batch.getClaimToken()) == null
                || batches.renewClaim(batch.getBatchId(), batch.getClaimToken()) != 1) {
            throw new ServiceException("批次执行权已变化，旧执行者不能写入", 409);
        }
        KbImportItem previous = batches.selectItem(batch.getBatchId(), index);
        if (previous != null) return previous;
        String key = record.path("clientKey").asString();
        String intent = record.path("intent").asString();
        if (QuestionRelationshipRevision.INTENT.equals(intent)) {
            return reviseRelationships(batch, index, record, evidence, key);
        }
        boolean update = "update".equals(intent);
        KbQuestion old = update ? questions.get(QuestionV2Validator.id(record.path("questionId"), false, key + ".questionId")) : null;
        if (update) {
            if (old.getRowVersion() != QuestionV2Validator.id(record.path("rowVersion"), true, key + ".rowVersion"))
                throw new ServiceException(key + " 题目已修改，请重新读取版本", 409);
            if (old.getV2RecordJson() == null)
                throw new ServiceException(key + " 的 v1 题元须先核对并迁入 v2 再修订", 409);
            if (record.has("creationKind") && !Objects.equals(record.path("creationKind").asString(), old.getCreationKind()))
                throw new ServiceException(key + " 普通修订不能改动创作身份", 409);
        }

        var prepared = content.prepare(old == null ? null : old.getV2RecordJson(), record, evidence,
                resources, batch.getSourceId());
        ObjectNode canonical = prepared.canonical();
        String provenance = prepared.provenance();
        Set<String> partKeys = prepared.partKeys();
        String indexText = prepared.indexText();
        JsonNode occurrence = evidence.path("examOccurrence");
        ObjectNode canonicalMetadata = (ObjectNode) canonical.path("metadata");

        KbImportIdentity identity = null;
        if (!update) {
            String digest = QuestionIntakeService.fingerprint(QuestionV2Validator.JSON.writeValueAsBytes(canonical));
            identity = batches.selectIdentity(batch.getCreateBy(), key);
            if (identity != null) {
                if (!digest.equals(identity.getRequestFingerprint()))
                    throw new ServiceException(key + " 外部键已对应其他内容；请按行版本修订", 409);
                KbQuestion reused = questions.get(identity.getQuestionId());
                if ("DELETED".equals(reused.getStatus()) || "RETIRED".equals(reused.getStatus()))
                    throw new ServiceException(key + " 外部键对应的题已停用", 409);
                return saveItem(batch, index, record, "REUSED", reused.getId(), "已存在，复用原题");
            }
            validateChapterSubjects(canonicalMetadata, key);
            identity = new KbImportIdentity();
            identity.setClientKey(key);
            identity.setCreateBy(batch.getCreateBy());
            identity.setQuestionId(0L);
            identity.setRequestFingerprint(digest);
            batches.insertIdentity(identity);
        }

        QuestionV2IntakeContent.stripRequestDerivation(canonical);
        KbQuestion input = projection(canonical, old, batch, record, key, provenance);
        QuestionV2IntakeContent.pruneResourceAliases((ObjectNode) canonical.path("sourceSnapshot"), input.getAssetIds());
        boolean contentChanged = !update || !sameRecord(old, canonical);
        if (update && contentChanged) {
            if ("READY".equals(old.getStatus())) {
                throw new ServiceException(key + " 正式题请使用同版审校修订；停用后可按草稿修订", 409);
            }
            validateChapterSubjects(canonicalMetadata, key);
        }
        KbQuestion saved;
        if (update) {
            for (KbOccurrence current : sources.occurrences(old.getId(), null)) {
                if (current.getV2PartScores() != null && current.getV2PartScores().stream()
                        .anyMatch(part -> !partKeys.contains(part.partKey()))) {
                    throw new ServiceException(key + " 小问仍有原卷分值引用，请先对齐出处", 409);
                }
            }
            saved = questions.updateImportedQuestion(input);
            if (saved.getRowVersion().equals(old.getRowVersion()) && contentChanged) {
                if (persistence.advanceQuestion(saved.getId(), saved.getRowVersion(), batch.getCreateBy()) != 1)
                    throw new ServiceException(key + " 题目版本冲突", 409);
                saved = questions.get(saved.getId());
            }
        } else if ("derive".equals(intent)) {
            long parentId = QuestionV2Validator.id(record.path("parentId"), false, key + ".parentId");
            var derivation = QuestionV2Validator.derivation(record, parentId, key);
            saved = questions.deriveImportedQuestion(parentId, input, derivation.auxiliaryParentIds(),
                    derivation.operation(), derivation.changeNote(), derivation.preservedNote());
        } else {
            saved = questions.createImportedQuestion(input);
        }
        canonical.put("questionId", saved.getId().toString());
        canonical.put("rowVersion", saved.getRowVersion().toString());
        canonical.put("status", saved.getStatus());
        JsonNode metadata = canonical.path("metadata");
        if (persistence.writeQuestion(saved.getId(), saved.getRowVersion(), canonical.toString(), indexText,
                legacyMethodsJson(metadata.path("methods")), nullableJson(metadata.path("goalTypes"))) != 1)
            throw new ServiceException(key + " 保存 v2 题元时题目版本变化", 409);
        if (contentChanged) {
            shared.savePublic(saved.getId(), saved.getRowVersion(), canonical, saved.getStemHash(),
                    input.getAssetIds(), batch.getCreateBy());
        }
        if (identity != null) {
            identity.setQuestionId(saved.getId());
            batches.updateIdentity(identity);
        }
        saveOccurrence(batch, saved, occurrence, update, partKeys);
        questions.bindReviewImport(saved, input, batch.getCreateBy(),
                identity == null ? provenance : identity.getRequestFingerprint());
        return saveItem(batch, index, record, "SUCCESS", saved.getId(), "导入成功");
    }

    private KbImportItem reviseRelationships(KbImportBatch batch, int index, JsonNode record, JsonNode evidence, String key) {
        long questionId = QuestionV2Validator.id(record.path("questionId"), false, key + ".questionId");
        long rowVersion = QuestionV2Validator.id(record.path("rowVersion"), true, key + ".rowVersion");
        long revision = QuestionV2Validator.id(record.path("expectedContentRevisionId"), false, key + ".expectedContentRevisionId");
        var current = persistence.lockPublicDraft(questionId);
        if (current == null) {
            throw new ServiceException(key + " 公共题不存在", 404);
        }
        if (!"DRAFT".equals(current.status())) {
            throw new ServiceException(key + " 仅公共草稿允许直接修订关系", 409);
        }
        if (current.rowVersion() != rowVersion) {
            throw new ServiceException(key + " 行版本已变化，请重新读取", 409);
        }
        QuestionRelationshipRevision.requireRevision(current.revisionId(), revision);
        if (!(QuestionV2Validator.JSON.readTree(current.recordJson() == null ? "null" : current.recordJson())
                instanceof ObjectNode canonical)) {
            throw new ServiceException(key + " 缺少 V2 题元，须待核", 409);
        }
        JsonNode links = record.path("metadata");
        QuestionRelationshipRevision.validateReferences(persistence, links, current.subject());
        if (QuestionRelationshipRevision.replace(canonical, links, evidence.path("missingKnowledgePointReason"))) {
            if (current.difficultyCoefficient() != null) {
                ((ObjectNode) canonical.path("metadata")).put("difficultyCoefficient",
                        new java.math.BigDecimal(current.difficultyCoefficient()));
            }
            canonical.put("rowVersion", Long.toString(rowVersion + 1));
            canonical.put("status", current.status());
            if (persistence.writePublicLinks(questionId, rowVersion, canonical.toString(), batch.getCreateBy()) != 1) {
                throw new ServiceException(key + " 公共题版本已变化", 409);
            }
            persistence.clearPublicPoints(questionId);
            List<Long> points = QuestionRelationshipRevision.points(links);
            if (!points.isEmpty()) {
                persistence.insertPublicPoints(questionId, points);
            }
            shared.savePublic(questionId, rowVersion + 1, canonical, current.stemHash(),
                    persistence.publicAssets(questionId), batch.getCreateBy());
        }
        return saveItem(batch, index, record, "SUCCESS", questionId, "公共草稿关系已核对保存");
    }

    private void validateChapterSubjects(JsonNode metadata, String key) {
        List<Long> nodes = metadata.path("chapterRefs").valueStream()
                .map(ref -> QuestionV2Validator.id(ref.path("nodeId"), false, key + ".chapterRefs.nodeId"))
                .toList();
        if (!nodes.isEmpty() && persistence.countChaptersBySubject(nodes, metadata.path("subject").asString()) != nodes.size())
            throw new ServiceException(key + ".chapterRefs 须引用同学科的已确认教材章节", 400);
    }

    private KbQuestion projection(ObjectNode record, KbQuestion old, KbImportBatch batch, JsonNode request,
                                  String key, String hash) {
        KbQuestion value = new KbQuestion();
        value.setIntakeV2(true);
        value.setShortCalculationReason(orNull(request.path("shortCalculationReason")));
        if (old != null) {
            value.setId(old.getId());
            value.setRowVersion(old.getRowVersion());
            value.setRemark(old.getRemark());
        }
        JsonNode metadata = record.path("metadata");
        value.setCreationKind(record.path("creationKind").asString());
        value.setTitle(metadata.has("title") ? metadata.path("title").asString()
                : record.path("stem").asString().strip().substring(0, Math.min(120, record.path("stem").asString().strip().length())));
        value.setSubject(metadata.path("subject").asString());
        value.setQuestionType(metadata.path("questionType").asString());
        value.setContentKind(metadata.path("contentKind").asString());
        value.setDifficulty(orNull(metadata.path("difficulty")));
        if (metadata.has("difficultyCoefficient") || request.path("metadata").has("difficultyCoefficient")) {
            value.setDifficultyCoefficient(metadata.hasNonNull("difficultyCoefficient")
                    ? metadata.get("difficultyCoefficient").decimalValue() : null);
        }
        value.setUnitKind(metadata.path("unitKind").asString("SINGLE"));
        value.setLayoutMode(record.has("items") || record.has("options") ? "STRUCTURED" : "PLAIN");
        value.setStemHtml(content.region(record, "stemHtml"));
        value.setAnswerHtml(content.region(record, "answerHtml"));
        value.setAnalysisHtml(content.region(record, "analysisHtml"));
        value.setStemText(html.text(value.getStemHtml()));
        value.setStemHash(QuestionIntakeService.fingerprint(value.getStemHtml().getBytes(StandardCharsets.UTF_8)));
        List<Long> kpIds = new ArrayList<>();
        for (JsonNode kp : metadata.path("kpIds")) kpIds.add(QuestionV2Validator.id(kp, false, "kpIds"));
        value.setKpIds(kpIds);
        value.setAssetIds(QuestionV2IntakeContent.assetIds(
                value.getStemHtml(), value.getAnswerHtml(), value.getAnalysisHtml()));
        value.setCreateBy(batch.getCreateBy());
        value.setUpdateBy(batch.getCreateBy());
        if (request.has("expectedParentRowVersion")) {
            value.setExpectedParentRowVersion(QuestionV2Validator.id(request.path("expectedParentRowVersion"), true, "expectedParentRowVersion"));
            value.setExpectedParentContentHash(request.path("expectedParentContentHash").asString());
        }
        value.setImportClientKey(key);
        value.setCandidateArticleHash(hash);
        value.setImportSourceId(batch.getSourceId());
        return value;
    }

    private boolean sameRecord(KbQuestion old, ObjectNode canonical) {
        ObjectNode previous = (ObjectNode) QuestionV2Validator.JSON.readTree(old.getV2RecordJson());
        QuestionV2IntakeContent.stripRequestDerivation(previous);
        previous.remove(List.of("status", "rowVersion", "questionId"));
        ObjectNode next = canonical.deepCopy();
        for (String name : List.of("status", "rowVersion", "questionId")) next.remove(name);
        return previous.equals(next);
    }

    private void saveOccurrence(KbImportBatch batch, KbQuestion saved, JsonNode entry, boolean update, Set<String> partKeys) {
        Long sourceId = batch.getSourceId();
        if (sourceId == null || update && entry.isMissingNode()) return;
        KbOccurrence row = new KbOccurrence();
        row.setIntakeV2(true);
        row.setQuestionId(saved.getId());
        row.setSourceId(sourceId);
        row.setQuestionNo(orNull(entry.path("questionNo")));
        row.setPageFrom(entry.has("pageFrom") ? entry.path("pageFrom").intValue() : null);
        row.setPageTo(entry.has("pageTo") ? entry.path("pageTo").intValue() : null);
        row.setScore(entry.hasNonNull("score") ? entry.path("score").decimalValue() : null);
        row.setEvidenceAssetId(QuestionV2Validator.optionalId(entry, "evidenceAssetId"));
        row.setMatchStatus("UNVERIFIED");
        row.setCreateBy(batch.getCreateBy());
        row.setUpdateBy(batch.getCreateBy());
        KbOccurrence existing = sources.occurrences(saved.getId(), sourceId).stream()
                .filter(old -> Objects.equals(old.getQuestionNo(), row.getQuestionNo())
                        && Objects.equals(old.getPageFrom(), row.getPageFrom())).findFirst().orElse(null);
        KbOccurrence written;
        if (existing == null) written = sources.createOccurrence(row);
        else {
            row.setId(existing.getId());
            row.setRowVersion(existing.getRowVersion());
            if (!entry.has("score")) row.setScore(existing.getScore());
            if (!entry.has("pageTo")) row.setPageTo(existing.getPageTo());
            if (!entry.has("evidenceAssetId")) row.setEvidenceAssetId(existing.getEvidenceAssetId());
            ObjectNode effective = (ObjectNode) entry.deepCopy();
            if (row.getScore() != null) effective.put("score", row.getScore());
            if (!entry.has("partScores") && existing.getV2PartScoresJson() != null) {
                effective.set("partScores", QuestionV2Validator.JSON.readTree(existing.getV2PartScoresJson()));
            }
            QuestionV2Validator.validateOccurrence(effective, row.getQuestionNo(), partKeys, true);
            written = sources.updateOccurrence(row);
        }
        if (entry.has("partScores") && persistence.writeScores(written.getId(), entry.path("partScores").toString()) != 1) {
            throw new ServiceException("保存出处原卷分项时记录变化", 409);
        }
    }

    private KbImportItem saveItem(KbImportBatch batch, int index, JsonNode record, String status, Long id, String message) {
        KbImportItem item = item(batch, index, record, status, id, message);
        batches.insertItem(item);
        return item;
    }

    static KbImportItem item(KbImportBatch batch, int index, JsonNode record, String status, Long id, String message) {
        KbImportItem item = new KbImportItem();
        item.setBatchId(batch.getBatchId());
        item.setItemOrder(index);
        item.setClientKey(record.path("clientKey").asString());
        item.setIntent(record.path("intent").asString());
        item.setStatus(status);
        item.setQuestionId(id);
        item.setMessage(message == null ? "录题失败" : message.substring(0, Math.min(message.length(), 500)));
        return item;
    }

    private static String legacyMethodsJson(JsonNode methods) {
        if (!methods.isArray()) return nullableJson(methods);
        // Keep the established name/role projection valid under its database CHECK.
        JsonNode projection = methods.deepCopy();
        for (JsonNode method : projection) ((ObjectNode) method).remove("methodCode");
        return projection.toString();
    }

    private static String nullableJson(JsonNode node) {
        return node.isMissingNode() || node.isNull() ? null : node.toString();
    }

    private static String orNull(JsonNode node) {
        return node.isMissingNode() || node.isNull() ? null : node.asString();
    }
}
