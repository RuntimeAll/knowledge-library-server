package com.ruoyi.knowledge.personalquestion;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.SecurityUtils;
import com.ruoyi.knowledge.importing.QuestionSharedContentService;
import com.ruoyi.knowledge.mapper.PersonalQuestionMapper;
import com.ruoyi.knowledge.personalquestion.PersonalQuestionModels.Content;
import com.ruoyi.knowledge.personalquestion.PersonalQuestionModels.CopyRow;
import com.ruoyi.knowledge.personalquestion.PersonalQuestionModels.Intake;
import com.ruoyi.knowledge.personalquestion.PersonalQuestionModels.Origin;
import java.util.List;
import java.util.Objects;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** All calls run under the caller's owner-scoped read-committed transaction. */
final class PersonalIntakeWriter {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final PersonalQuestionMapper mapper;
    private final QuestionSharedContentService history;

    PersonalIntakeWriter(PersonalQuestionMapper mapper, QuestionSharedContentService history) {
        this.mapper = mapper;
        this.history = history;
    }

    static JsonNode reference(String source) {
        if (source == null || !source.stripLeading().startsWith("{")) return JSON.createObjectNode();
        try {
            return JSON.readTree(source);
        } catch (RuntimeException badJson) {
            throw new ServiceException("无效的个人题来源", 400);
        }
    }

    private static void check(boolean ok) {
        if (!ok) throw new ServiceException("请核对本人的题目、来源、母题及版本", 409);
    }

    static void digest(String value) {
        if (value == null || !value.matches("[0-9a-f]{64}")) throw new ServiceException("原件摘要不正确", 400);
    }

    static String identity(String subject, String type, Content data, JsonNode source) {
        String key = PersonalIntakeContent.fingerprint(subject, type, data);
        String parent = source.path("personalParentId").asString("");
        if (!parent.isEmpty()) return PersonalQuestionSnapshot.stemHash("personal:" + parent + ":" + key);
        if (source.has("publicParentId")) return PersonalQuestionSnapshot.stemHash(
                "public:" + source.path("publicParentId").asString("") + ":" + key);
        return key;
    }

    private void validateParent(long owner, JsonNode ref, Intake input, Content data) {
        boolean variant = "paper-variants".equals(ref.path("role").asString(""));
        boolean hasParent = ref.has("personalParentId") || ref.has("personalParentRowVersion")
                || ref.has("personalParentRevisionId");
        if (!hasParent) {
            check(!variant || (ref.path("publicParentId").asString("").matches("[1-9][0-9]*")
                    && ref.path("publicParentRowVersion").asString("").matches("[0-9]+")));
            return;
        }
        check(variant && !ref.has("publicParentId") && !ref.has("publicParentRowVersion"));
        String digest = ref.path("sourceDigest").asString("");
        digest(digest);
        long id;
        try {
            id = Long.parseLong(ref.path("personalParentId").asString(""));
        } catch (NumberFormatException invalid) {
            throw new ServiceException("个人母题号错误", 400);
        }
        CopyRow row = mapper.lockCopy(owner, id);
        check(id > 0 && row != null && row.sourceQuestionId() == null && row.contentRevisionId() != null
                && Long.toString(id).equals(ref.path("personalParentId").asString(""))
                && Long.toString(row.rowVersion()).equals(ref.path("personalParentRowVersion").asString(""))
                && row.contentRevisionId().toString().equals(ref.path("personalParentRevisionId").asString(""))
                && input.subject().equals(row.subject()) && !data.stemHtml().equals(row.stemHtml())
                && !mapper.originalSources(owner, digest, id).isEmpty());
    }

    void store(long owner, Intake input, Content data, String request) {
        var ref = reference(input.sourceRef());
        validateParent(owner, ref, input, data);
        String hash = identity(input.subject(), input.questionType(), data, ref);
        mapper.insertDirect(owner, hash, data, input.subject(), input.questionType());
        CopyRow row = mapper.lockDirect(owner, hash);
        check(row != null && row.subject().equals(input.subject()) && row.questionType().equals(input.questionType())
                && row.stemHtml().equals(data.stemHtml()));
        Origin origin;
        if (row.contentRevisionId() == null) {
            var snapshot = PersonalQuestionSnapshot.intake(input, data);
            if (ref.has("personalParentId")) {
                var parent = snapshot.withObjectProperty("sourceSnapshot").putObject("personalParent");
                parent.put("id", ref.get("personalParentId").asString());
                parent.put("rowVersion", ref.get("personalParentRowVersion").asString());
                parent.put("contentRevisionId", ref.get("personalParentRevisionId").asString());
            }
            long revision = save(row.id(), row.rowVersion(), data, snapshot);
            origin = new Origin(input.sourceKey(), input.sourceRef(), request, row.id(), row.rowVersion(), revision);
        } else {
            var saved = enrich(owner, row, data, null);
            origin = new Origin(input.sourceKey(), input.sourceRef(), request, row.id(), saved.version(), saved.revision());
        }
        mapper.bindOrigin(owner, origin);
    }

    private long save(long id, long version, Content data, ObjectNode snapshot) {
        return history.savePersonal(id, version, PersonalQuestionSnapshot.withIdentity(snapshot, id, version),
                PersonalQuestionSnapshot.stemHash(data.stemHtml()), List.of(), SecurityUtils.getUsername());
    }

    record Saved(long version, long revision) {}

    static Content filled(CopyRow row, Content input) {
        // Never erase or overwrite a teacher's existing solution. Do not splice an
        // analysis from a different answer into that solution.
        String answer = row.answerHtml() == null ? input.answerHtml() : row.answerHtml();
        boolean agrees = input.answerHtml() == null || Objects.equals(answer, input.answerHtml());
        String analysis = row.analysisHtml() == null && agrees ? input.analysisHtml() : row.analysisHtml();
        return new Content(row.title(), row.stemHtml(), input.stemText(), answer, analysis);
    }

    private Saved enrich(long owner, CopyRow row, Content data, CopyRow duplicate) {
        Content next = filled(row, data);
        if (Objects.equals(row.answerHtml(), next.answerHtml()) && Objects.equals(row.analysisHtml(), next.analysisHtml())) {
            return new Saved(row.rowVersion(), row.contentRevisionId());
        }
        var stored = mapper.copySnapshot(owner, row.id());
        check(stored != null && Objects.equals(stored.revisionId(), row.contentRevisionId()));
        var record = PersonalQuestionSnapshot.parse(stored.snapshot());
        PersonalQuestionSnapshot.update(record, row, next);
        if (duplicate != null) {
            record.withObjectProperty("sourceSnapshot").putObject("mergedFrom")
                    .put("id", Long.toString(duplicate.id())).put("rowVersion", Long.toString(duplicate.rowVersion()))
                    .put("contentRevisionId", Long.toString(duplicate.contentRevisionId()));
        }
        check(mapper.updateCopy(owner, row.id(), row.rowVersion(), next) == 1);
        long version = row.rowVersion() + 1;
        return new Saved(version, save(row.id(), version, next, record));
    }

    // Only an explicitly identified, unedited, complementary legacy pair may be merged.
    // Keep the old physical record and revision for audit. Its sole key follows the retained original.
    void merge(long owner, Origin original, Origin solved) {
        check(original != null && solved != null && original.copyId() != null && solved.copyId() != null);
        if (original.copyId().equals(solved.copyId())) return;
        var left = reference(original.sourceRef());
        var right = reference(solved.sourceRef());
        check(List.of("paper-transcribe", "original-paper-grading").contains(left.path("role").asString(""))
                && "paper-solve".equals(right.path("role").asString(""))
                && left.hasNonNull("number") && left.hasNonNull("page")
                && Objects.equals(left.get("number"), right.get("number"))
                && Objects.equals(left.get("page"), right.get("page")));
        CopyRow keep = mapper.lockCopy(owner, original.copyId());
        CopyRow extra = mapper.lockCopy(owner, solved.copyId());
        check(unmodified(keep, original) && unmodified(extra, solved)
                && keep.subject().equals(extra.subject()) && keep.questionType().equals(extra.questionType())
                && keep.stemHtml().equals(extra.stemHtml()) && keep.answerHtml() == null && keep.analysisHtml() == null
                && extra.answerHtml() != null && !mapper.hasDerived(owner, extra.id())
                && mapper.directSources(owner, extra.id()).equals(List.of(solved))
                && mapper.copyAssets(owner, List.of(keep.id(), extra.id())).isEmpty());
        Content data = new Content(keep.title(), keep.stemHtml(),
                org.jsoup.Jsoup.parseBodyFragment(keep.stemHtml()).body().text(), extra.answerHtml(), extra.analysisHtml());
        Saved merged = enrich(owner, keep, data, extra);
        check(mapper.relocateSource(owner, solved.sourceKey(), extra.id(), keep.id(), merged.version(), merged.revision()) == 1);
    }

    private boolean unmodified(CopyRow row, Origin origin) {
        return row != null && row.sourceQuestionId() == null && !row.hasPoint() && row.rowVersion() == 0
                && origin.copyVersion() == 0 && Objects.equals(row.contentRevisionId(), origin.revisionId());
    }
}
