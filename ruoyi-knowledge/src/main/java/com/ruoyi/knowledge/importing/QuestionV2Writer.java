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
import com.ruoyi.knowledge.storage.domain.KbAsset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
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
    private final IKbAssetService assets;
    private final KbHtmlCodec html;
    private final QuestionSharedContentService shared;

    public QuestionV2Writer(KbImportMapper batches, QuestionV2Mapper persistence, IKbQuestionService questions,
                            IKbSourceService sources, IKbAssetService assets, KbHtmlCodec html,
                            QuestionSharedContentService shared) {
        this.batches = batches;
        this.persistence = persistence;
        this.questions = questions;
        this.sources = sources;
        this.assets = assets;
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

        Map<String, KbAsset> images = new HashMap<>();
        Set<String> used = new LinkedHashSet<>();
        QuestionV2Validator.figures(record, resources, used, key);
        Map<Long, KbAsset> byId = new HashMap<>();
        used.stream().map(resources::get).distinct().sorted().forEach(id -> byId.put(id, picture(id)));
        used.forEach(alias -> images.put(alias, byId.get(resources.get(alias))));
        ObjectNode incoming = (ObjectNode) record.deepCopy();
        sanitize(incoming, images);
        ObjectNode canonical = update ? merge(old.getV2RecordJson(), incoming) : incoming;
        ObjectNode canonicalMetadata = (ObjectNode) canonical.path("metadata");
        if (canonicalMetadata.path("difficultyCoefficient").isNull()) canonicalMetadata.remove("difficultyCoefficient");
        if (update) QuestionV2Extensions.validate(canonicalMetadata, canonical.path("creationKind").asString(), key);
        canonical.remove(List.of("intent", "clientKey", "clearFields"));
        canonical.put("schemaVersion", "kb-question-records/v2");
        Set<String> partKeys = QuestionV2Validator.structure(canonical, key, true);
        JsonNode occurrence = evidence.path("examOccurrence");
        if (!occurrence.isMissingNode()) QuestionV2Validator.validateOccurrence(occurrence, key, partKeys, true);
        ObjectNode body = sourceBody(canonical);
        JsonNode priorRecord = update ? QuestionV2Validator.JSON.readTree(old.getV2RecordJson()) : null;
        String provenance = priorRecord != null && priorRecord.hasNonNull("sourceFingerprint") && body.equals(sourceBody(priorRecord))
                ? priorRecord.path("sourceFingerprint").asString() : provenanceHash(body, byId);
        canonical.put("sourceFingerprint", provenance);
        canonical.put("sourceFingerprintVersion", "question-source/v2-sha256");

        String indexText = QuestionV2Validator.index(canonical.path("stem").asString() + "\n"
                + canonical.path("items").valueStream().map(part -> part.path("stem").asString())
                        .reduce("", (first, next) -> first + "\n" + next));
        canonical.put("normalizedStemText", indexText);
        canonical.put("normalizedStemTextVersion", QuestionV2Validator.INDEX_VERSION);
        ObjectNode snapshot = canonical.path("sourceSnapshot").isObject()
                ? (ObjectNode) canonical.path("sourceSnapshot") : canonical.putObject("sourceSnapshot");
        if (batch.getSourceId() != null) snapshot.put("sourceId", Long.toString(batch.getSourceId()));
        ObjectNode savedEvidence = snapshot.path("intakeEvidence").isObject()
                ? (ObjectNode) snapshot.path("intakeEvidence") : snapshot.putObject("intakeEvidence");
        evidence.properties().forEach(field -> savedEvidence.set(field.getKey(), field.getValue()));
        if (evidence.has("missingKnowledgePointReason"))
            snapshot.set("missingKnowledgePointReason", evidence.path("missingKnowledgePointReason"));
        if (!images.isEmpty()) {
            ObjectNode mapping = snapshot.path("resources").isObject()
                    ? (ObjectNode) snapshot.path("resources") : snapshot.putObject("resources");
            used.forEach(alias -> mapping.put(alias, Long.toString(images.get(alias).getAssetId())));
        }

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

        stripRequestDerivation(canonical);
        KbQuestion input = projection(canonical, old, batch, record, key, provenance);
        pruneResourceAliases(snapshot, input.getAssetIds());
        boolean contentChanged = !update || !sameRecord(old, canonical);
        if (update && contentChanged) validateChapterSubjects(canonicalMetadata, key);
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

    private static void pruneResourceAliases(ObjectNode snapshot, List<Long> assets) {
        if (!(snapshot.path("resources") instanceof ObjectNode aliases)) return;
        Set<String> used = new java.util.HashSet<>();
        assets.forEach(asset -> used.add(asset.toString()));
        aliases.remove(aliases.properties().stream()
                .filter(field -> !used.contains(field.getValue().asString())).map(Map.Entry::getKey).toList());
    }

    private static void stripRequestDerivation(ObjectNode record) {
        JsonNode type = record.path("derivation").path("variantType");
        record.remove(QuestionV2Validator.DERIVATION_FIELDS);
        if (type.isString()) record.putObject("derivation").set("variantType", type);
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
        value.setStemHtml(region(record, "stemHtml"));
        value.setAnswerHtml(region(record, "answerHtml"));
        value.setAnalysisHtml(region(record, "analysisHtml"));
        value.setStemText(html.text(value.getStemHtml()));
        value.setStemHash(QuestionIntakeService.fingerprint(value.getStemHtml().getBytes(StandardCharsets.UTF_8)));
        List<Long> kpIds = new ArrayList<>();
        for (JsonNode kp : metadata.path("kpIds")) kpIds.add(QuestionV2Validator.id(kp, false, "kpIds"));
        value.setKpIds(kpIds);
        Set<Long> linked = new LinkedHashSet<>();
        for (String fragment : List.of(value.getStemHtml(), value.getAnswerHtml(), value.getAnalysisHtml())) {
            for (Element img : Jsoup.parseBodyFragment(fragment).select("img[data-asset-id]"))
                linked.add(Long.valueOf(img.attr("data-asset-id")));
        }
        value.setAssetIds(List.copyOf(linked));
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

    private String region(JsonNode record, String name) {
        Element outside = new Element("section").attr("data-part", "stemHtml".equals(name) ? "stem"
                : "answerHtml".equals(name) ? "answer" : "analysis");
        outside.html(record.path(name).asString());
        if ("stemHtml".equals(name) && record.has("options")) renderOptions(outside, record.path("options"), false);
        JsonNode items = record.path("items");
        if (items.isArray() && ("stemHtml".equals(name) || items.valueStream().anyMatch(item -> item.has(name)))) {
            Element group = outside.appendElement("div").attr("data-kb-role", "group").attr("data-columns", "1");
            for (JsonNode item : items) {
                Element div = group.appendElement("div").attr("data-item-key", item.path("key").asString())
                        .html(item.path(name).asString());
                if ("stemHtml".equals(name) && item.has("options")) renderOptions(div, item.path("options"), true);
            }
        }
        return html.sanitize(outside);
    }

    private void renderOptions(Element parent, JsonNode options, boolean nested) {
        Element container = parent.appendElement(nested ? "ol" : "div");
        if (!nested) container.attr("data-kb-role", "options");
        for (JsonNode option : options) {
            String key = option.path("key").asString();
            Element line = container.appendElement(nested ? "li" : "div");
            if (nested) line.appendElement("strong").text(key + ". ");
            else line.attr("data-option-key", key);
            if (option.has("html")) line.append(option.path("html").asString());
            else line.appendText(option.path("text").asString());
        }
    }

    private void sanitize(ObjectNode content, Map<String, KbAsset> images) {
        for (String field : List.of("stemHtml", "answerHtml", "analysisHtml", "html")) {
            if (!content.has(field)) continue;
            Element block = new Element("section").attr("data-part", "answerHtml".equals(field) ? "answer"
                    : "analysisHtml".equals(field) ? "analysis" : "stem").html(content.path(field).asString());
            QuestionV2Validator.require(block.select("[data-kb-role],[data-item-key],[data-option-key]").isEmpty(),
                    field + " 的小问与选项结构须填写在 JSON 字段");
            for (Element image : block.select("img")) {
                KbAsset asset = images.get(image.attr("src"));
                image.attr("src", "kb-asset:" + asset.getAssetId()).attr("data-asset-id", asset.getAssetId().toString());
            }
            for (Element math : block.select("math")) {
                Element annotation = math.selectFirst("annotation[encoding=application/x-tex]");
                String expression = annotation == null ? QuestionV2Validator.project(math.outerHtml()) : annotation.text();
                math.replaceWith(new Element("span").attr("data-latex", expression));
            }
            content.put(field, html.sanitize(block));
        }
        for (String group : List.of("options", "items")) {
            for (JsonNode child : content.path(group)) sanitize((ObjectNode) child, images);
        }
    }

    private KbAsset picture(Long id) {
        KbAsset asset = assets.requireReady(id);
        if (!"QUESTION_IMAGE".equals(asset.getPurpose()) || asset.getContentType() == null
                || !asset.getContentType().startsWith("image/") || asset.getSha256() == null) {
            throw new ServiceException("无效的题图资产 " + id, 400);
        }
        return asset;
    }

    private static ObjectNode sourceBody(JsonNode record) {
        ObjectNode body = QuestionV2Validator.JSON.createObjectNode();
        for (String name : List.of("stemHtml", "options", "items")) {
            if (record.has(name)) body.set(name, record.path(name).deepCopy());
        }
        for (JsonNode part : body.path("items")) ((ObjectNode) part).remove(List.of("answerHtml", "analysisHtml", "stem"));
        return body;
    }

    private String provenanceHash(ObjectNode record, Map<Long, KbAsset> byId) {
        rewriteHashes(record, byId);
        return QuestionIntakeService.fingerprint(QuestionV2Validator.JSON.writeValueAsBytes(record));
    }

    private void rewriteHashes(ObjectNode content, Map<Long, KbAsset> byId) {
        for (String name : List.of("stemHtml", "html")) {
            if (!content.has(name)) continue;
            var parsed = Jsoup.parseBodyFragment(content.path(name).asString());
            parsed.outputSettings().prettyPrint(false);
            for (Element image : parsed.select("img")) {
                Long id = Long.valueOf(image.attr("data-asset-id"));
                KbAsset asset = byId.computeIfAbsent(id, this::picture);
                image.removeAttr("data-asset-id").attr("src", "sha256:" + asset.getSha256());
            }
            content.put(name, parsed.body().html());
        }
        for (String group : List.of("options", "items"))
            for (JsonNode item : content.path(group)) rewriteHashes((ObjectNode) item, byId);
    }

    private ObjectNode merge(String oldJson, ObjectNode patch) {
        ObjectNode canonical = (ObjectNode) QuestionV2Validator.JSON.readTree(oldJson);
        for (var field : patch.properties()) {
            if ("metadata".equals(field.getKey())) {
                var metadata = (ObjectNode) canonical.path("metadata");
                field.getValue().properties().forEach(value -> {
                    if ("methods".equals(value.getKey())) {
                        preserveMethodCodes(metadata.path("methods"), value.getValue());
                    }
                    if ("kpIds".equals(value.getKey())) {
                        var ids = new LinkedHashSet<>(QuestionRelationshipRevision.points(metadata));
                        value.getValue().valueStream().map(id -> QuestionRelationshipRevision.positiveId(id, "kpIds"))
                                .forEach(ids::add);
                        var merged = metadata.putArray("kpIds");
                        ids.forEach(id -> merged.add(id.toString()));
                    } else {
                        metadata.set(value.getKey(), value.getValue());
                    }
                });
            } else if (!Set.of("questionId", "rowVersion", "creationKind", "clearFields").contains(field.getKey())) {
                canonical.set(field.getKey(), field.getValue());
            }
        }
        for (JsonNode field : patch.path("clearFields")) canonical.remove(field.asString());
        return canonical;
    }

    // Older clients can resend names and roles. Keep existing codes across unambiguous role changes.
    private void preserveMethodCodes(JsonNode previous, JsonNode incoming) {
        if (incoming.isEmpty()) return;
        for (JsonNode old : previous) {
            if (!old.hasNonNull("methodCode")) continue;
            List<JsonNode> sameName = incoming.valueStream()
                    .filter(method -> method.path("name").equals(old.path("name"))).toList();
            JsonNode target = sameName.stream()
                    .filter(method -> method.path("role").equals(old.path("role"))).findFirst()
                    .orElse(sameName.size() == 1 ? sameName.get(0) : null);
            if (target == null || target.hasNonNull("methodCode")) {
                throw new ServiceException("解法修订不能隐式移除已有编码或产生归属歧义", 409);
            }
            ((ObjectNode) target).set("methodCode", old.get("methodCode"));
        }
    }

    private boolean sameRecord(KbQuestion old, ObjectNode canonical) {
        ObjectNode previous = (ObjectNode) QuestionV2Validator.JSON.readTree(old.getV2RecordJson());
        stripRequestDerivation(previous);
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
