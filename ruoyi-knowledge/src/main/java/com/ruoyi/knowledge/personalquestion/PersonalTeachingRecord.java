package com.ruoyi.knowledge.personalquestion;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.importing.QuestionRelationshipRevision;
import com.ruoyi.knowledge.personalquestion.PersonalQuestionModels.CopyRow;
import java.util.ArrayList;
import java.util.List;
import org.jsoup.Jsoup;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** One reviewed, immutable owner/version pin. No user-supplied solution text is accepted. */
record PersonalTeachingRecord(long owner, long question, long version, long revision,
                              long kp, long kpVersion, long node, long nodeVersion, long outline,
                              long outlineVersion, long method, String code, int definition,
                              String evidence, String review, boolean verified) {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    static final String STAMP = "teachingReview";
    static final String REVIEWER = "growth-independent-v1";
    private static final String REF = "growth:v1:[a-f0-9]{64}";

    record Body(String part, String answer, String reasoning) {}

    static PersonalTeachingRecord parse(JsonNode input) {
        if (input == null || !input.isObject() || !input.path("solutionVerified").isBoolean()) throw invalid();
        String evidence = string(input, "evidenceRef", REF);
        String review = string(input, "reviewRef", REF);
        long definition = number(input, "definitionVersion", false);
        if (definition > Integer.MAX_VALUE || evidence.equals(review)) throw invalid();
        return new PersonalTeachingRecord(number(input,"ownerId",false), number(input,"questionId",false),
                number(input,"rowVersion",true), number(input,"contentRevisionId",false),
                number(input,"kpId",false), number(input,"kpVersion",true),
                number(input,"nodeId",false), number(input,"nodeVersion",true),
                number(input,"outlineId",false), number(input,"outlineVersion",true),
                number(input,"methodId",false), string(input,"methodCode","[A-Z][A-Z0-9_]{0,63}"),
                (int) definition, evidence, review, input.path("solutionVerified").booleanValue());
    }

    private static String string(JsonNode input, String field, String pattern) {
        var value = input.path(field);
        if (!value.isString() || !value.asString().matches(pattern)) throw invalid();
        return value.asString();
    }

    private static long number(JsonNode input, String field, boolean zero) {
        String value = string(input, field, zero ? "0|[1-9][0-9]{0,18}" : "[1-9][0-9]{0,18}");
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            throw invalid();
        }
    }

    private static ServiceException invalid() {
        return new ServiceException("请核对教学审核凭据和版本", 400);
    }

    static ServiceException conflict() {
        return new ServiceException("题版、教学关系或定义已变化，请重新读回核对", 409);
    }

    String fingerprint() {
        return PersonalQuestionSnapshot.stemHash(JSON.writeValueAsString(this));
    }

    boolean replayed(ObjectNode snapshot) {
        return fingerprint().equals(stamp(snapshot).path("request").asString(""));
    }

    static JsonNode stamp(ObjectNode snapshot) {
        return snapshot.path("sourceSnapshot").path(STAMP);
    }

    // Preserve teacher-supplied relationships, and never replace a different primary.
    void attach(ObjectNode snapshot, String name) {
        ObjectNode meta = snapshot.withObjectProperty("metadata");
        JsonNode previous = stamp(snapshot);
        ObjectNode pending = snapshot.withObjectProperty("sourceSnapshot").putObject(STAMP);
        pending.put("request", fingerprint()).put("reviewer", REVIEWER)
                .put("fromRowVersion", Long.toString(version)).put("fromContentRevisionId", Long.toString(revision))
                .put("evidenceRef", evidence).put("reviewRef", review).put("definitionVersion", definition)
                .put("kpVersion", kpVersion).put("nodeVersion", nodeVersion).put("outlineVersion", outlineVersion);
        ObjectNode patch = JSON.createObjectNode();
        String point = Long.toString(kp);
        if (meta.path("kpIds").isEmpty()) {
            patch.putArray("kpIds").add(point);
            pending.put("addedKp", true);
        } else {
            if (!point.equals(meta.path("primaryKpId").asString(""))) throw conflict();
            patch.set("kpIds", meta.path("kpIds").deepCopy());
            pending.put("addedKp", previous.path("addedKp").asBoolean(false));
        }
        patch.put("primaryKpId", point);
        String chapter = Long.toString(node);
        if (meta.path("chapterRefs").isEmpty()) {
            patch.putArray("chapterRefs").addObject().put("nodeId", chapter).put("role", "PRIMARY");
            pending.put("addedChapter", true);
        } else {
            boolean matches = meta.path("chapterRefs").valueStream().anyMatch(c ->
                    chapter.equals(c.path("nodeId").asString("")) && "PRIMARY".equals(c.path("role").asString("")));
            if (!matches) throw conflict();
            patch.set("chapterRefs", meta.path("chapterRefs").deepCopy());
            pending.put("addedChapter", previous.path("addedChapter").asBoolean(false));
        }
        if (meta.path("methods").isEmpty()) {
            meta.putArray("methods").addObject().put("name", name).put("methodCode", code).put("role", "MAIN");
            pending.put("addedMethod", true);
        } else {
            List<JsonNode> main = meta.path("methods").valueStream()
                    .filter(m -> "MAIN".equals(m.path("role").asString(""))).toList();
            if (main.size() != 1 || !name.equals(main.get(0).path("name").asString(""))
                    || !code.equals(main.get(0).path("methodCode").asString(""))) throw conflict();
            pending.put("addedMethod", previous.path("addedMethod").asBoolean(false));
        }
        QuestionRelationshipRevision.validate(patch, nullReason(), "metadata");
        QuestionRelationshipRevision.replace(snapshot, patch, nullReason());
    }

    private static JsonNode nullReason() {
        return tools.jackson.databind.node.JsonNodeFactory.instance.missingNode();
    }

    // A manually changed kp/chapter is already in the new snapshot. Do not erase it.
    static void invalidate(ObjectNode snapshot, boolean manualLinks) {
        var prior = stamp(snapshot);
        if (!prior.isObject()) return;
        var meta = snapshot.withObjectProperty("metadata");
        if (prior.path("addedMethod").asBoolean(false)) meta.remove("methods");
        if (!manualLinks && prior.path("addedKp").asBoolean(false)) {
            meta.putArray("kpIds");
            meta.putNull("primaryKpId");
        }
        if (!manualLinks && prior.path("addedChapter").asBoolean(false)) meta.putArray("chapterRefs");
        snapshot.withObjectProperty("sourceSnapshot").remove(STAMP);
    }

    static List<Body> answers(CopyRow row, ObjectNode snapshot) {
        List<Body> parts = new ArrayList<>();
        var items = snapshot.path("items");
        if (items.isArray()) {
            if (items.size() > 64) return List.of();
            for (var item : items) {
                String key = item.path("key").asString("");
                if (!key.matches("[A-Za-z0-9_.-]{1,64}")) return List.of();
                parts.add(new Body(key, text(item.path("answerHtml").asString("")),
                        text(item.path("analysisHtml").asString(""))));
            }
        } else {
            parts.add(new Body("", text(row.answerHtml()), text(row.analysisHtml())));
        }
        if (parts.stream().anyMatch(part -> part.answer.isBlank() || part.reasoning.isBlank()
                || part.answer.length() > 4000 || part.reasoning.length() > 4000)) return List.of();
        return List.copyOf(parts);
    }

    private static String text(String html) {
        if (html == null || html.isBlank()) return "";
        var body = Jsoup.parseBodyFragment(html).body();
        for (var formula : body.select("[data-latex]")) formula.text(formula.attr("data-latex"));
        return body.text().strip();
    }
}
