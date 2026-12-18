package com.ruoyi.knowledge.importing;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.html.KbHtmlCodec;
import com.ruoyi.knowledge.storage.IKbAssetService;
import com.ruoyi.knowledge.storage.domain.KbAsset;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** Canonical V2 intake content, used both when writing and when verifying a stored update. */
final class QuestionV2IntakeContent {
    record Prepared(ObjectNode canonical, Set<String> partKeys, String indexText, String provenance) { }

    private final IKbAssetService assets;
    private final KbHtmlCodec html;

    QuestionV2IntakeContent(IKbAssetService assets, KbHtmlCodec html) {
        this.assets = assets;
        this.html = html;
    }

    Prepared prepare(String previous, JsonNode record, JsonNode evidence, Map<String, Long> resources, Long sourceId) {
        String key = record.path("clientKey").asString();
        Map<String, KbAsset> images = new HashMap<>();
        Set<String> used = new LinkedHashSet<>();
        QuestionV2Validator.figures(record, resources, used, key);
        Map<Long, KbAsset> byId = new HashMap<>();
        used.stream().map(resources::get).distinct().sorted().forEach(id -> byId.put(id, picture(id)));
        used.forEach(alias -> images.put(alias, byId.get(resources.get(alias))));
        ObjectNode incoming = (ObjectNode) record.deepCopy();
        sanitize(incoming, images);
        ObjectNode canonical = previous == null ? incoming : merge(previous, incoming);
        ObjectNode canonicalMetadata = (ObjectNode) canonical.path("metadata");
        if (canonicalMetadata.path("difficultyCoefficient").isNull()) canonicalMetadata.remove("difficultyCoefficient");
        if (previous != null) QuestionV2Extensions.validate(canonicalMetadata, canonical.path("creationKind").asString(), key);
        canonical.remove(List.of("intent", "clientKey", "clearFields"));
        canonical.put("schemaVersion", "kb-question-records/v2");
        Set<String> partKeys = QuestionV2Validator.structure(canonical, key, true);
        JsonNode occurrence = evidence.path("examOccurrence");
        if (!occurrence.isMissingNode()) QuestionV2Validator.validateOccurrence(occurrence, key, partKeys, true);
        ObjectNode body = sourceBody(canonical);
        JsonNode priorRecord = previous == null ? null : QuestionV2Validator.JSON.readTree(previous);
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
        if (sourceId != null) snapshot.put("sourceId", sourceId.toString());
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

        return new Prepared(canonical, partKeys, indexText, provenance);
    }

    ObjectNode replayUpdate(String previous, JsonNode requested, JsonNode evidence,
            Map<String, Long> resources, Long sourceId, long questionId) {
        var canonical = prepare(previous, requested, evidence, resources, sourceId).canonical();
        stripRequestDerivation(canonical);
        pruneResourceAliases((ObjectNode) canonical.path("sourceSnapshot"),
                assetIds(region(canonical, "stemHtml"), region(canonical, "answerHtml"), region(canonical, "analysisHtml")));
        canonical.put("questionId", Long.toString(questionId));
        return QuestionSharedContentService.snapshot(canonical);
    }

    static List<Long> assetIds(String stem, String answer, String analysis) {
        Set<Long> linked = new LinkedHashSet<>();
        for (String fragment : List.of(stem, answer, analysis)) {
            for (Element img : Jsoup.parseBodyFragment(fragment).select("img[data-asset-id]")) {
                linked.add(Long.valueOf(img.attr("data-asset-id")));
            }
        }
        return List.copyOf(linked);
    }

    static void pruneResourceAliases(ObjectNode snapshot, List<Long> assets) {
        if (!(snapshot.path("resources") instanceof ObjectNode aliases)) return;
        Set<String> used = new java.util.HashSet<>();
        assets.forEach(asset -> used.add(asset.toString()));
        aliases.remove(aliases.properties().stream()
                .filter(field -> !used.contains(field.getValue().asString())).map(Map.Entry::getKey).toList());
    }

    static void stripRequestDerivation(ObjectNode record) {
        JsonNode type = record.path("derivation").path("variantType");
        record.remove(QuestionV2Validator.DERIVATION_FIELDS);
        if (type.isString()) record.putObject("derivation").set("variantType", type);
    }

    String region(JsonNode record, String name) {
        return region(record, name, html);
    }

    static String region(JsonNode record, String name, KbHtmlCodec html) {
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

    private static void renderOptions(Element parent, JsonNode options, boolean nested) {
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
}
