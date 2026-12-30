package com.ruoyi.knowledge.personalquestion;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.domain.KbQuestion;
import com.ruoyi.knowledge.dto.QuestionReadRecord;
import com.ruoyi.knowledge.personalquestion.PersonalQuestionModels.Content;
import com.ruoyi.knowledge.personalquestion.PersonalQuestionModels.CopyRow;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Keeps an owner's HTML edits and structured snapshot in the same revision. */
final class PersonalQuestionSnapshot {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final List<String> BODY = List.of("stem", "stemHtml", "answerHtml", "analysisHtml",
            "items", "options", "metadata", "normalizedStemText", "normalizedStemTextVersion");

    private PersonalQuestionSnapshot() {
    }

    static ObjectNode from(KbQuestion source) {
        String stored = source.getV2RecordJson();
        if (stored == null) {
            var legacy = QuestionReadRecord.from(source);
            ObjectNode record = JSON.valueToTree(legacy);
            record.retain("metadata", "stemHtml", "answerHtml", "analysisHtml", "options");
            if (record.get("options") != null && record.get("options").isNull()) {
                record.remove("options");
            }
            record.put("stem", text(legacy.stemHtml()));
            if (source.getUnitKind() != null) {
                record.withObjectProperty("metadata").put("unitKind", source.getUnitKind());
            }
            return record;
        }
        ObjectNode record = parse(stored);
        String reason = record.path("sourceSnapshot").path("missingKnowledgePointReason").asString(null);
        record.retain(BODY);
        if (reason != null) {
            record.putObject("sourceSnapshot").put("missingKnowledgePointReason", reason);
        }
        record.put("schemaVersion", "kb-question-records/v2");
        return record;
    }

    static ObjectNode intake(PersonalQuestionModels.Intake input, Content content) {
        ObjectNode record = JSON.createObjectNode();
        record.put("schemaVersion", "kb-question-records/v2");
        var body = Jsoup.parseBodyFragment(content.stemHtml()).body();
        var group = childRole(body, "group");
        var options = childRole(body, "options");
        if (group != null) {
            var items = record.putArray("items");
            for (var child : group.children()) {
                items.addObject().put("key", child.attr("data-item-key")).put("questionType", input.questionType());
            }
        }
        if (options != null) {
            var choices = record.putArray("options");
            for (var child : options.children()) {
                choices.addObject().put("key", child.attr("data-option-key"));
            }
        }
        var meta = record.putObject("metadata");
        meta.put("title", content.title()).put("subject", input.subject()).put("questionType", input.questionType())
                .put("unitKind", group == null ? "SINGLE" : "GROUP").put("contentKind", "EXERCISE");
        meta.putArray("kpIds");
        meta.putArray("chapterRefs");
        meta.putNull("primaryKpId");
        record.putObject("sourceSnapshot").put("channel", "feishu")
                .put("sourceKey", input.sourceKey()).put("sourceRef", input.sourceRef());
        updateRegion(record, "stemHtml", content.stemHtml());
        updateRegion(record, "answerHtml", content.answerHtml());
        updateRegion(record, "analysisHtml", content.analysisHtml());
        return record;
    }

    static ObjectNode parse(String json) {
        return (ObjectNode) JSON.readTree(json);
    }

    static ObjectNode withIdentity(ObjectNode record, long id, long version) {
        record.put("questionId", Long.toString(id));
        record.put("rowVersion", Long.toString(version));
        return record;
    }

    static void update(ObjectNode record, CopyRow previous, Content edited) {
        if (!Objects.equals(previous.stemHtml(), edited.stemHtml())
                || !Objects.equals(previous.answerHtml(), edited.answerHtml())
                || !Objects.equals(previous.analysisHtml(), edited.analysisHtml())
                || !Objects.equals(previous.title(), edited.title())) {
            PersonalTeachingRecord.invalidate(record, false);
        }
        record.withObjectProperty("metadata").put("title", edited.title());
        if (!Objects.equals(previous.stemHtml(), edited.stemHtml())) {
            updateRegion(record, "stemHtml", edited.stemHtml());
            record.remove(List.of("normalizedStemText", "normalizedStemTextVersion"));
        }
        if (!Objects.equals(previous.answerHtml(), edited.answerHtml())) {
            updateRegion(record, "answerHtml", edited.answerHtml());
        }
        if (!Objects.equals(previous.analysisHtml(), edited.analysisHtml())) {
            updateRegion(record, "analysisHtml", edited.analysisHtml());
        }
    }

    private static void updateRegion(ObjectNode record, String field, String html) {
        boolean stem = "stemHtml".equals(field);
        var parsed = Jsoup.parseBodyFragment(html == null ? "" : html);
        parsed.outputSettings().prettyPrint(false);
        Element body = parsed.body();
        JsonNode items = record.path("items");
        if (items.isArray()) {
            Element group = childRole(body, "group");
            if (group != null || stem) {
                if (group == null || group.childrenSize() != items.size()) {
                    throw structureChanged();
                }
                int index = 0;
                for (JsonNode item : items) {
                    Element part = group.child(index++);
                    if (!item.path("key").asString().equals(part.attr("data-item-key"))) {
                        throw structureChanged();
                    }
                    updatePart((ObjectNode) item, field, part, true);
                }
                group.remove();
            } else {
                items.forEach(item -> ((ObjectNode) item).remove(field));
            }
        }
        updatePart(record, field, body, false);
    }

    private static void updatePart(ObjectNode record, String field, Element body, boolean nested) {
        if ("stemHtml".equals(field) && record.path("options").isArray()) {
            Element options = nested ? body.lastElementChild() : childRole(body, "options");
            if (options == null || (nested && !"ol".equals(options.normalName())) ||
                    options.childrenSize() != record.path("options").size()) {
                throw structureChanged();
            }
            int index = 0;
            for (JsonNode option : record.path("options")) {
                Element line = options.child(index++);
                String key = option.path("key").asString();
                if (nested) {
                    Element marker = line.firstElementChild();
                    if (!"li".equals(line.normalName()) || marker == null || !"strong".equals(marker.normalName()) ||
                            !(key + ".").equals(marker.text())) {
                        throw structureChanged();
                    }
                    marker.remove();
                } else if (!key.equals(line.attr("data-option-key"))) {
                    throw structureChanged();
                }
                if (!hasContent(line)) {
                    throw structureChanged();
                }
                ((ObjectNode) option).put("html", line.html()).put("text", line.text());
            }
            options.remove();
        }
        if (nested && "stemHtml".equals(field) && !hasContent(body)) {
            throw structureChanged();
        }
        if (hasContent(body)) {
            record.put(field, body.html());
        } else {
            record.remove(field);
        }
        if ("stemHtml".equals(field)) {
            record.put("stem", body.text());
        }
    }

    private static Element childRole(Element parent, String role) {
        return parent.children().stream()
                .filter(child -> role.equals(child.attr("data-kb-role"))).findFirst().orElse(null);
    }

    private static boolean hasContent(Element element) {
        return !element.text().isBlank() || element.selectFirst("img,svg,[data-latex],table") != null;
    }

    private static String text(String html) {
        return Jsoup.parseBodyFragment(html == null ? "" : html).body().text();
    }

    static String stemHash(String stemHtml) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(stemHtml.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    private static ServiceException structureChanged() {
        return new ServiceException("编辑副本时请保留原有小问和选项的编号及顺序", 400);
    }
}
