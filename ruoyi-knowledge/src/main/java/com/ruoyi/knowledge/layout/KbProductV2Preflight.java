package com.ruoyi.knowledge.layout;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.catalog.KbOutlineScope;
import com.ruoyi.knowledge.composition.CompositionRules;
import com.ruoyi.knowledge.composition.KbCompositionService;
import com.ruoyi.knowledge.domain.KbQuestion;
import com.ruoyi.knowledge.mapper.KbCompositionMapper;
import com.ruoyi.knowledge.mapper.KbLayoutMapper;
import com.ruoyi.knowledge.review.KbQualityRead;
import com.ruoyi.knowledge.review.KbReviewService;
import com.ruoyi.knowledge.service.IKbQuestionService;
import org.jsoup.Jsoup;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.ruoyi.knowledge.service.impl.KnowledgeRules.found;
import static com.ruoyi.knowledge.service.impl.KnowledgeRules.text;

/** Read-only checks for a new rendering baseline. Submission must repeat checks under locks. */
@Service
public class KbProductV2Preflight {
    private static final String SCHEMA = "kb-product/v2";
    private static final ObjectMapper JSON_VIEW = new ObjectMapper();
    private static final Set<String> ROLES = Set.of("STUDENT", "INLINE_ANSWER", "ANSWER_ONLY");

    public record CompositionRef(String compositionId, Integer structureVersion) {}
    public record TemplateRef(String templateId, Integer versionNo, String definitionHash) {}
    public record QuestionRef(String slotId, String questionId, String rowVersion) {}
    public record Record(String title, String type, CompositionRef compositionRef, TemplateRef templateRef,
            List<QuestionRef> questionRefs, Map<String, Object> parameters, List<String> outputRoles) {
        @com.fasterxml.jackson.annotation.JsonAnySetter
        public void rejectUnknown(String name, Object value) {
            require(false, "预检不支持成品字段 " + name, 400);
        }
    }
    public record Source(String kind) {}
    public record Request(String schemaVersion, String idempotencyKey, Source source, Record record,
                          List<KbOutlineScope> outlineScopes) {
        @com.fasterxml.jackson.annotation.JsonAnySetter
        public void rejectUnknown(String name, Object value) {
            require(false, "预检不支持信封字段 " + name, 400);
        }
    }
    public record Receipt(String schemaVersion, int positionCount, int uniqueQuestionCount,
            CompositionRef compositionRef, TemplateRef templateRef, Map<String, Object> resolvedParameters) {}

    private final KbCompositionService compositions;
    private final KbCompositionMapper compositionRecords;
    private final KbLayoutMapper layouts;
    private final IKbExperienceService experiences;
    private final IKbQuestionService questions;
    private final KbReviewService reviews;

    public KbProductV2Preflight(KbCompositionService compositions, KbCompositionMapper compositionRecords,
            KbLayoutMapper layouts, IKbExperienceService experiences, IKbQuestionService questions,
            KbReviewService reviews) {
        this.compositions = compositions;
        this.compositionRecords = compositionRecords;
        this.layouts = layouts;
        this.experiences = experiences;
        this.questions = questions;
        this.reviews = reviews;
    }

    @KbQualityRead
    @Transactional(readOnly = true)
    public Receipt validate(Request request) {
        return prepare(request, false).receipt();
    }

    record Prepared(Receipt receipt, KbExperienceVersion version, KbRenderV2Snapshot snapshot) {}

    Prepared prepare(Request request, boolean lockTemplate) {
        require(request != null && SCHEMA.equals(request.schemaVersion()), "生产契约版本无效", 400);
        require(request.source() != null && "RENDERED".equals(request.source().kind()), "仅支持生成预检", 400);
        text(request.idempotencyKey(), "幂等键", 128);
        Record record = request.record();
        require(record != null && record.compositionRef() != null && record.templateRef() != null,
                "缺少成品本体或版本引用", 400);
        text(record.title(), "成品主标题", 260);
        Set<String> roles = roles(record.outputRoles());
        JSONObject tree = composition(record);
        TemplateRef ref = record.templateRef();
        long templateId = parseId(ref.templateId(), false, "模板 ID");
        require(ref.versionNo() != null && ref.versionNo() > 0, "模板版次无效", 400);
        Long id = found(layouts.selectV2ProductTemplateVersion(templateId, ref.versionNo()));
        if (lockTemplate) found(layouts.lockVersion(id));
        var version = experiences.usableVersion(id);
        var definition = KbTemplateV2Contract.requirePublished(
                version, templateId, ref.versionNo(), ref.definitionHash(), record.type());
        var resolved = KbTemplateV2Contract.resolveParameters(definition,
                JSON_VIEW.valueToTree(record.parameters() == null ? Map.of() : record.parameters()),
                JSON_VIEW.valueToTree(tree.get("nodes")));
        var structure = CompositionRules.validate(tree, true);
        List<CompositionRules.Slot> ordered = CompositionRules.orderedSlots(structure);
        int uniqueCount = verifyQuestions(ordered, record.questionRefs(), roles.size() > 1 || !roles.contains("STUDENT"));
        var receipt = new Receipt(SCHEMA, ordered.size(), uniqueCount, record.compositionRef(), ref, asMap(resolved));
        var slots = new java.util.ArrayList<KbRenderV2Snapshot.Slot>();
        for (int i = 0; i < ordered.size(); i++) {
            var slot = ordered.get(i);
            var question = record.questionRefs().get(i);
            var parts = slot.partScores().stream()
                    .map(part -> new KbRenderV2Snapshot.PartScore(part.partKey(), part.value())).toList();
            slots.add(new KbRenderV2Snapshot.Slot(slot.key(), slot.nodeId(),
                    question.questionId(), question.rowVersion(), slot.score(), parts));
        }
        var snapshot = new KbRenderV2Snapshot(SCHEMA, record.title(), record.type(),
                record.compositionRef(), ref, tree, asMap(definition.body()), receipt.resolvedParameters(), List.copyOf(slots));
        return new Prepared(receipt, version, snapshot);
    }

    private JSONObject composition(Record record) {
        var ref = record.compositionRef();
        require(ref.structureVersion() != null && ref.structureVersion() > 0, "组合结构版本无效", 400);
        JSONObject tree = compositions.version(parseId(ref.compositionId(), false, "组合 ID"), ref.structureVersion());
        require("FINALIZED".equals(tree.getString("status")), "组合未定稿", 409);
        require(record.type() != null && record.type().equals(tree.getString("type")), "成品类型与组合不一致", 400);
        return tree;
    }

    private int verifyQuestions(List<CompositionRules.Slot> slots, List<QuestionRef> refs, boolean needsAnswers) {
        require(refs != null && slots.size() == refs.size(), "题位未全部绑定", 400);
        List<Long> ids = slots.stream().map(CompositionRules.Slot::questionId).distinct().toList();
        reviews.assertUsable(ids);
        Map<Long, KbQuestion> loaded = new HashMap<>();
        questions.getMany(ids).forEach(question -> loaded.put(question.getId(), question));
        Map<Long, JSONObject> records = new HashMap<>();
        for (int i = 0; i < slots.size(); i++) {
            CompositionRules.Slot slot = slots.get(i);
            QuestionRef ref = refs.get(i);
            require(ref != null && slot.key().equals(ref.slotId())
                    && slot.questionId() == parseId(ref.questionId(), false, "题目 ID"),
                    "题位 " + slot.key() + " 绑定错误", 400);
            KbQuestion question = found(loaded.get(slot.questionId()));
            require(question.getRowVersion() == parseId(ref.rowVersion(), true, "题目行版本"),
                    "题位 " + slot.key() + " 题版已升版", 409);
            JSONObject record = records.computeIfAbsent(slot.questionId(), this::questionRecord);
            Set<String> partKeys = new HashSet<>();
            var parts = record.getJSONArray("items");
            if (parts != null) {
                for (int j = 0; j < parts.size(); j++) {
                    JSONObject part = parts.getJSONObject(j);
                    partKeys.add(part.getString("key"));
                    require(!needsAnswers || hasAnswer(part.getString("answerHtml")),
                            "题位 " + slot.key() + " 小问 " + part.getString("key") + " 缺答案", 400);
                }
            }
            require(!needsAnswers || !partKeys.isEmpty() || hasAnswer(question.getAnswerHtml()),
                    "题位 " + slot.key() + " 缺答案", 400);
            CompositionRules.validatePartScores(slot, partKeys);
        }
        return ids.size();
    }

    private JSONObject questionRecord(long id) {
        String raw = compositionRecords.questionRecord(id);
        return raw == null ? new JSONObject() : JSON.parseObject(raw);
    }

    private static boolean hasAnswer(String html) {
        if (html == null) return false;
        var body = Jsoup.parseBodyFragment(html).body();
        return !body.text().isBlank() || !body.select("img,svg,math").isEmpty();
    }

    private static Set<String> roles(List<String> input) {
        require(input != null && !input.isEmpty() && input.size() <= ROLES.size(), "缺少文件角色", 400);
        Set<String> result = new HashSet<>();
        for (String role : input) require(role != null && ROLES.contains(role) && result.add(role), "文件角色错误或重复", 400);
        return result;
    }

    private static long parseId(String input, boolean allowZero, String field) {
        require(input != null && input.matches(allowZero ? "0|[1-9][0-9]{0,18}" : "[1-9][0-9]{0,18}"),
                field + " 格式无效", 400);
        try {
            return Long.parseLong(input);
        } catch (NumberFormatException e) {
            throw new ServiceException("PRODUCT_V2_PREFLIGHT｜" + field + " 超出范围", 400);
        }
    }

    private static void require(boolean passed, String message, int code) {
        if (!passed) throw new ServiceException("PRODUCT_V2_PREFLIGHT｜" + message, code);
    }

    private static Map<String, Object> asMap(JsonNode json) {
        return JSON_VIEW.convertValue(json, new com.fasterxml.jackson.core.type.TypeReference<>() {});
    }
}
