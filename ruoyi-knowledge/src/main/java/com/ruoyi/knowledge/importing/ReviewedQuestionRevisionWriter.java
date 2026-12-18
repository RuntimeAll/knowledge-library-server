package com.ruoyi.knowledge.importing;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.domain.KbQuestion;
import com.ruoyi.knowledge.html.KbHtmlCodec;
import com.ruoyi.knowledge.importing.mapper.QuestionV2Mapper;
import com.ruoyi.knowledge.importing.mapper.ReviewedQuestionRevisionMapper;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.node.JsonNodeFactory;

/** Applies only the reviewed difficulty, relationship and answer fields; preserves original stem and occurrences. */
@Component
public class ReviewedQuestionRevisionWriter {
    private static final Set<String> FIELDS = Set.of("difficulty", "kpIds", "primaryKpId", "chapterRefs",
            "answerHtml", "analysisHtml", "parts");
    private static final Set<String> PART_FIELDS = Set.of("key", "answerHtml", "analysisHtml");

    private final ReviewedQuestionRevisionMapper mapper;
    private final QuestionV2Mapper links;
    private final QuestionSharedContentService shared;
    private final KbHtmlCodec html;

    public ReviewedQuestionRevisionWriter(ReviewedQuestionRevisionMapper mapper, QuestionV2Mapper links,
            QuestionSharedContentService shared, KbHtmlCodec html) {
        this.mapper = mapper;
        this.links = links;
        this.shared = shared;
        this.html = html;
    }

    public record Candidate(ObjectNode canonical, List<Long> points, String difficulty, String answer, String analysis) { }

    public Candidate candidate(KbQuestion current, ObjectNode patch) {
        if (patch.propertyNames().stream().anyMatch(field -> !FIELDS.contains(field))) {
            throw new ServiceException("修订只允许难度、考点与章节、答案及解析字段", 400);
        }
        ObjectNode canonical = snapshot(current);
        if (!(canonical.path("metadata") instanceof ObjectNode metadata)
                || !"kb-question-records/v2".equals(canonical.path("schemaVersion").asString())) {
            throw new ServiceException("缺少可保真复用的 V2 题元", 409);
        }
        if (patch.has("difficulty")) {
            QuestionV2Validator.require(Set.of("EASY", "MEDIUM", "HARD").contains(patch.path("difficulty").asString()),
                    "难度须为 EASY、MEDIUM 或 HARD");
            metadata.set("difficulty", patch.get("difficulty"));
        } else if (current.getDifficulty() != null) {
            metadata.put("difficulty", current.getDifficulty());
        }
        if (current.getDifficultyCoefficient() != null) {
            metadata.put("difficultyCoefficient", current.getDifficultyCoefficient());
        }
        String difficulty = metadata.path("difficulty").asString(null);
        List<Long> points = updateLinks(canonical, metadata, patch, current);
        if (patch.has("parts")) {
            JsonNode parts = patch.get("parts");
            QuestionV2Validator.require(parts.isArray() && !parts.isEmpty() && parts.size() <= 200,
                    "parts 须对应当前题目的既有小问");
            Set<String> seen = new HashSet<>();
            for (JsonNode part : parts) {
                QuestionV2Validator.require(part.isObject() && part.propertyNames().stream().allMatch(PART_FIELDS::contains),
                        "小问修订只允许 key、答案和解析");
                var key = QuestionV2Validator.text(part.path("key"), 64, "parts.key");
                QuestionV2Validator.require(seen.add(key) && (part.has("answerHtml") || part.has("analysisHtml")),
                        "小问键重复或未提供答案与解析字段");
                var target = canonical.path("items").valueStream().filter(item -> key.equals(item.path("key").asString()))
                        .findFirst().orElseThrow(() -> new ServiceException("未找到对应的既有小问 " + key, 409));
                updateField((ObjectNode) target, part, "answerHtml");
                updateField((ObjectNode) target, part, "analysisHtml");
            }
        }
        updateField(canonical, patch, "answerHtml");
        updateField(canonical, patch, "analysisHtml");

        boolean answerChanged = changeIn(patch, "answerHtml");
        boolean analysisChanged = changeIn(patch, "analysisHtml");
        String answer = answerChanged ? QuestionV2IntakeContent.region(canonical, "answerHtml", html) : current.getAnswerHtml();
        String analysis = analysisChanged ? QuestionV2IntakeContent.region(canonical, "analysisHtml", html) : current.getAnalysisHtml();
        if (answerChanged || analysisChanged) {
            // A revision cannot introduce or remove image references or change a question's stem asset relation.
            var before = assetLocations(current.getStemHtml(), current.getAnswerHtml(), current.getAnalysisHtml());
            var after = assetLocations(current.getStemHtml(), answer, analysis);
            QuestionV2Validator.require(before.equals(after) && current.getAssetIds().containsAll(after),
                    "答案和解析修订须保持原有图件与题图关系");
        }
        canonical.put("questionId", current.getId().toString());
        canonical.put("rowVersion", Long.toString(current.getRowVersion() + 1));
        canonical.put("status", "READY");
        return new Candidate(canonical, points, difficulty, answer, analysis);
    }

    private List<Long> updateLinks(ObjectNode canonical, ObjectNode metadata, ObjectNode patch, KbQuestion current) {
        ObjectNode values = QuestionV2Validator.JSON.createObjectNode();
        var oldPoints = values.putArray("kpIds");
        var storedPoints = new HashSet<>(current.getKpIds());
        // Preserve existing teaching order when the V2 value and the live relation agree.
        var ordered = QuestionRelationshipRevision.points(metadata);
        (ordered.size() == storedPoints.size() && storedPoints.equals(new HashSet<>(ordered)) ? ordered : current.getKpIds())
                .forEach(id -> oldPoints.add(id.toString()));
        if (patch.has("kpIds")) { values.set("kpIds", patch.get("kpIds")); }
        values.set("primaryKpId", patch.has("primaryKpId") ? patch.get("primaryKpId") : metadata.path("primaryKpId"));
        if (!values.hasNonNull("primaryKpId") || values.path("primaryKpId").isMissingNode()) {
            values.putNull("primaryKpId");
        }
        values.set("chapterRefs", patch.has("chapterRefs") ? patch.get("chapterRefs") : metadata.path("chapterRefs"));
        if (values.path("chapterRefs").isMissingNode()) { values.putArray("chapterRefs"); }
        if (values.path("kpIds").isEmpty()) {
            throw new ServiceException("须用已核对的同学科考点完成此题关系", 409);
        }
        QuestionRelationshipRevision.validate(values, JsonNodeFactory.instance.missingNode(), "patch");
        QuestionRelationshipRevision.validateReferences(links, values, current.getSubject());
        QuestionRelationshipRevision.replace(canonical, values, JsonNodeFactory.instance.missingNode());
        return QuestionRelationshipRevision.points(values);
    }

    private ObjectNode snapshot(KbQuestion current) {
        if (current.getV2RecordJson() != null) {
            JsonNode saved = QuestionV2Validator.JSON.readTree(current.getV2RecordJson());
            if (saved instanceof ObjectNode canonical) { return canonical; }
            throw new ServiceException("已有 V2 题元格式异常，须核对历史原件", 409);
        }
        // A plain legacy exercise can keep its original article byte for byte, including numbered paragraphs.
        if (!"SINGLE".equals(current.getUnitKind()) || "CHOICE".equals(current.getQuestionType())
                || !Jsoup.parseBodyFragment(current.getStemHtml()).select("[data-kb-role],[data-item-key],[data-option-key]").isEmpty()) {
            throw new ServiceException("历史题缺少可复用的小问或选项结构，须先与原件核对", 409);
        }
        ObjectNode canonical = QuestionV2Validator.JSON.createObjectNode();
        canonical.put("schemaVersion", "kb-question-records/v2");
        canonical.put("creationKind", current.getCreationKind());
        canonical.put("stemHtml", current.getStemHtml());
        canonical.put("stem", QuestionV2Validator.project(current.getStemHtml()));
        if (current.getAnswerHtml() != null) { canonical.put("answerHtml", current.getAnswerHtml()); }
        if (current.getAnalysisHtml() != null) { canonical.put("analysisHtml", current.getAnalysisHtml()); }
        var metadata = canonical.putObject("metadata");
        metadata.put("title", current.getTitle());
        metadata.put("subject", current.getSubject());
        metadata.put("contentKind", current.getContentKind());
        metadata.put("questionType", current.getQuestionType());
        metadata.put("unitKind", current.getUnitKind());
        if (current.getSourceNote() != null) { metadata.put("sourceNote", current.getSourceNote()); }
        return canonical;
    }

    private void updateField(ObjectNode target, JsonNode patch, String field) {
        if (!patch.has(field)) { return; }
        String text = QuestionV2Validator.text(patch.path(field), 120_000, field);
        var fragment = new Element("section").attr("data-part", "answerHtml".equals(field) ? "answer" : "analysis").html(text);
        QuestionV2Validator.require(fragment.select("[data-kb-role],[data-item-key],[data-option-key]").isEmpty(),
                "请在 parts 中分别传入小问答案和解析");
        String safe = html.sanitize(fragment);
        QuestionV2Validator.require(!safe.isBlank(), field + " 清理后无内容");
        target.put(field, safe);
    }

    private static boolean changeIn(ObjectNode patch, String field) {
        return patch.has(field) || patch.path("parts").valueStream().anyMatch(part -> part.has(field));
    }

    private static List<Long> assetLocations(String stem, String answer, String analysis) {
        return java.util.stream.Stream.of(stem, answer, analysis)
                .flatMap(fragment -> Jsoup.parseBodyFragment(Objects.toString(fragment, "")).select("img").stream())
                .map(image -> {
                    var id = image.attr("data-asset-id");
                    if (!id.matches("[1-9][0-9]{0,18}") || !("kb-asset:" + id).equals(image.attr("src"))) {
                        throw new ServiceException("答案或解析包含尚未登记的图件", 400);
                    }
                    return Long.valueOf(id);
                })
                .toList();
    }

    public void stage(KbQuestion current, Candidate candidate, String actor) {
        if (mapper.write(current.getId(), current.getRowVersion(), candidate.canonical().toString(),
                candidate.difficulty(), candidate.answer(), candidate.analysis(), actor) != 1) {
            throw new ServiceException("题目行版本已变化，请重新读取", 409);
        }
        if (!new HashSet<>(current.getKpIds()).equals(new HashSet<>(candidate.points()))) {
            links.clearPublicPoints(current.getId());
            links.insertPublicPoints(current.getId(), candidate.points());
        }
    }

    public String sharedHash(Candidate candidate) {
        return QuestionSharedContentService.snapshotHash(candidate.canonical());
    }

    public Long revisionId(long questionId) { return shared.publicRevisionId(questionId); }

    public long saveShared(KbQuestion staged, Candidate candidate, String actor) {
        return shared.savePublic(staged.getId(), staged.getRowVersion(), candidate.canonical(), staged.getStemHash(),
                staged.getAssetIds(), actor);
    }

    public String bootstrapHash(KbQuestion approved) {
        return QuestionSharedContentService.snapshotHash(snapshot(approved));
    }

    public boolean currentSharedMatches(KbQuestion approved) {
        return shared.publicSnapshotMatches(approved.getId(), bootstrapHash(approved));
    }

    public long bootstrapShared(KbQuestion approved, String actor) {
        return shared.savePublic(approved.getId(), approved.getRowVersion(), snapshot(approved), approved.getStemHash(),
                approved.getAssetIds(), actor);
    }

    public boolean chaptersMatch(long questionId) { return mapper.invalidChapters(questionId) == 0; }
}
