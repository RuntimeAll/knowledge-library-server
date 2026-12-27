package com.ruoyi.knowledge.teachergrading;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.SecurityUtils;
import com.ruoyi.knowledge.mapper.KbCompositionMapper;
import com.ruoyi.knowledge.mapper.TeacherGradingMapper;
import com.ruoyi.knowledge.review.KbReviewService;
import com.ruoyi.knowledge.teachergrading.GradingJournal.Question;
import com.ruoyi.knowledge.teachergrading.GradingJournal.Write;
import com.ruoyi.knowledge.teachergrading.TeacherGradingModels.Answer;
import com.ruoyi.knowledge.teachergrading.TeacherGradingModels.Edit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/** Resolves references in one batch. It never exposes a public question body, render job or attached file. */
@Component
public class GradingQuestionBindings {
    private final TeacherGradingMapper mapper;
    private final KbReviewService reviews;
    private final KbCompositionMapper compositions;

    public GradingQuestionBindings(TeacherGradingMapper mapper, KbReviewService reviews, KbCompositionMapper compositions) {
        this.mapper = mapper;
        this.reviews = reviews;
        this.compositions = compositions;
    }

    List<Write> initial(Edit edit) {
        var slots = slots(edit);
        var ids = edit.items().stream().map(Answer::questionId).filter(Objects::nonNull)
                .map(Long::valueOf).distinct().sorted().toList();
        Map<Long, Question> allowed = ids.isEmpty() ? Map.of() :
                mapper.publicQuestions(ids, reviews.approvalJson()).stream()
                        .collect(Collectors.toMap(Question::id, Function.identity()));
        var rows = new ArrayList<Write>();
        for (Answer answer : edit.items()) {
            if (edit.materialId() != null && (answer.questionId() == null
                    || !answer.questionId().equals(slots.get(answer.positionKey())))) {
                throw GradingRules.invalid("题位与试卷版本不符");
            }
            String evidence = null;
            if (answer.questionId() != null) {
                var question = allowed.get(Long.valueOf(answer.questionId()));
                if (question == null || !edit.subject().equals(question.subject())) {
                    throw new ServiceException("未找到可用的同学科公共题", 404);
                }
                if (question.rowVersion() != Long.parseLong(answer.questionRowVersion())) {
                    throw new ServiceException("公共题版本不一致，请核对所用版本", 409);
                }
                evidence = question.evidence();
            }
            rows.add(new Write(rows.size() + 1, 1, 1, edit.submittedAt(), null, null,
                    binding(answer, evidence), evidence, GradingTimeline.capture(answer), answer));
        }
        return rows;
    }

    static String binding(Answer answer, String evidence) {
        if (answer.questionId() == null) {
            return "MANUAL";
        }
        return matches(answer, evidence) ? "MATCHED" : "PENDING";
    }

    private static boolean matches(Answer answer, String evidence) {
        if (evidence == null) {
            return false;
        }
        JSONObject source = JSON.parseObject(evidence);
        if (source.getString("stemHash") == null) {
            return false;
        }
        var parts = source.getJSONArray("items");
        if (answer.unitKey() != null && (parts == null || !parts.contains(answer.unitKey()))) {
            return false;
        }
        var options = source.getJSONArray("options");
        return answer.selectedOptions().isEmpty() || (options != null && options.containsAll(answer.selectedOptions()));
    }

    private Map<String, String> slots(Edit edit) {
        if (edit.materialId() == null) {
            return Map.of();
        }
        if (!SecurityUtils.hasPermi("knowledge:material:query")) {
            throw new ServiceException("没有试卷查看权限", 403);
        }
        String json = compositions.version(Long.parseLong(edit.materialId()), edit.materialStructureVersion());
        JSONObject version = json == null ? null : JSON.parseObject(json);
        if (version == null || !"FINALIZED".equals(version.getString("status")) || version.getJSONArray("slots") == null) {
            throw new ServiceException("未找到可用的定稿试卷版本", 404);
        }
        Map<String, String> slots = new HashMap<>();
        for (JSONObject slot : version.getJSONArray("slots").toJavaList(JSONObject.class)) {
            if (slots.put(slot.getString("slotId"), slot.getString("questionId")) != null) {
                throw new ServiceException("试卷题位重复，请先核对原卷", 409);
            }
        }
        return slots;
    }
}
