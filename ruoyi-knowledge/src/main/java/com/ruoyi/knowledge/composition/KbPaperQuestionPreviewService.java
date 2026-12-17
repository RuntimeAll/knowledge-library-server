package com.ruoyi.knowledge.composition;

import com.alibaba.fastjson2.JSONObject;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.domain.KbQuestion;
import com.ruoyi.knowledge.dto.KbQuestionQuery;
import com.ruoyi.knowledge.dto.QuestionReadRecord;
import com.ruoyi.knowledge.importing.dto.KbRecordsRequest.Option;
import com.ruoyi.knowledge.mapper.KbPaperQuestionPreviewMapper;
import com.ruoyi.knowledge.mapper.KbQuestionMapper;
import com.ruoyi.knowledge.review.KbReviewService;
import com.ruoyi.knowledge.review.ReviewModels.QuestionAsset;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Preview the stems in an exact paper version. The ordinary question-bank search rules still govern reuse. */
@Service
public class KbPaperQuestionPreviewService {
    private static final Logger log = LoggerFactory.getLogger(KbPaperQuestionPreviewService.class);
    private static final Set<String> PREVIEW_STATES = Set.of("DRAFT", "READY");
    private static final int MAX_SLOTS = 500;

    private final KbCompositionService compositions;
    private final KbPaperQuestionPreviewMapper papers;
    private final KbQuestionMapper questions;
    private final KbReviewService reviews;

    public KbPaperQuestionPreviewService(KbCompositionService compositions, KbPaperQuestionPreviewMapper papers,
            KbQuestionMapper questions, KbReviewService reviews) {
        this.compositions = compositions;
        this.papers = papers;
        this.questions = questions;
        this.reviews = reviews;
    }

    public record Preview(JSONObject composition, List<Stem> questions) { }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Stem(String id, String rowVersion, String stemHtml, String subject, String questionType,
                       String unitKind, String layoutMode, String status, List<String> assetIds,
                       boolean reusable, StructuredOptions record) { }

    public record StructuredOptions(String questionId, String rowVersion, String stemHtml, List<Option> options) { }

    @Transactional(readOnly = true)
    public Preview read(long id, int version) {
        if (id < 1 || version < 1) {
            throw new ServiceException("请指定有效的试卷编号及结构版本", 400);
        }
        JSONObject composition = compositions.version(id, version);
        if (!"EXAM".equals(composition.getString("type"))) {
            throw new ServiceException("该版本没有试卷题面", 404);
        }
        var slots = composition.getJSONArray("slots");
        if (slots == null || slots.size() > MAX_SLOTS) {
            throw new ServiceException("试卷题位结构无效", 409);
        }
        List<Long> ids = new java.util.ArrayList<>(slots.size());
        for (int i = 0; i < slots.size(); i++) {
            Long questionId = slots.getJSONObject(i).getLong("questionId");
            if (questionId == null || questionId < 1) {
                throw new ServiceException("试卷题位编号无效", 409);
            }
            ids.add(questionId);
        }
        ids = ids.stream().distinct().toList();
        if (ids.isEmpty()) {
            return new Preview(composition, List.of());
        }

        var byId = questions.selectTeacherPageBodies(ids).stream()
                .filter(q -> PREVIEW_STATES.contains(q.getStatus()))
                .collect(Collectors.toMap(KbQuestion::getId, Function.identity()));
        var reusable = reusableQuestionIds(byId);
        boolean original = papers.hasCataloguedExamSource(id, version);
        List<Long> visible = ids.stream().filter(qid -> byId.containsKey(qid) && (original || reusable.contains(qid)))
                .toList();
        Map<Long, List<String>> assets = visible.isEmpty() ? Map.of()
                : questions.selectAssetsForQuestions(visible).stream().collect(Collectors.groupingBy(
                        QuestionAsset::questionId, Collectors.mapping(a -> a.assetId().toString(), Collectors.toList())));
        var stems = visible.stream()
                .map(qid -> project(byId.get(qid), reusable.contains(qid), assets.getOrDefault(qid, List.of())))
                .toList();
        return new Preview(composition, stems);
    }

    private Set<Long> reusableQuestionIds(Map<Long, KbQuestion> byId) {
        var ready = byId.values().stream().filter(q -> "READY".equals(q.getStatus())).map(KbQuestion::getId).toList();
        if (ready.isEmpty()) {
            return Set.of();
        }
        var query = new KbQuestionQuery();
        query.setPurpose("NORMAL");
        query.setIds(ready);
        query.useMisiaiPublication(reviews.misiaiPublicationEnabled());
        try {
            query.setApprovalJson(reviews.approvalJson(ready));
        } catch (ServiceException unavailable) {
            log.warn("Approval projection unavailable for paper preview; hiding reuse controls");
            return Set.of();
        }
        return new HashSet<>(questions.selectTeacherPageIds(query));
    }

    static Stem project(KbQuestion question, boolean reusable, List<String> assets) {
        // This read projection contains no answers, solutions, internal records or review details.
        question.setKpIds(List.of());
        var record = QuestionReadRecord.from(question);
        var options = record.options() == null ? null
                : new StructuredOptions(record.questionId(), record.rowVersion(), record.stemHtml(), record.options());
        return new Stem(record.questionId(), record.rowVersion(), question.getStemHtml(), question.getSubject(),
                question.getQuestionType(), question.getUnitKind(), question.getLayoutMode(), question.getStatus(),
                assets, reusable, options);
    }
}
