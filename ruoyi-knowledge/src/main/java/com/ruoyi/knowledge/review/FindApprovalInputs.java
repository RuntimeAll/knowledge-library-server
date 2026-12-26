package com.ruoyi.knowledge.review;

import com.ruoyi.knowledge.domain.KbQuestion;
import com.ruoyi.knowledge.mapper.KbQuestionMapper;
import com.ruoyi.knowledge.mapper.KbReviewMapper;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Request-local inputs for the same complete snapshot as KbReviewService.current and snapshot. */
final class FindApprovalInputs {
    private FindApprovalInputs() { }

    static Map<Long, KbQuestion> load(KbQuestionMapper questions, List<Long> ids) {
        var batch = bounded(ids);
        if (batch.isEmpty()) { return Map.of(); }
        Map<Long, KbQuestion> rows = new HashMap<>();
        for (var row : questions.selectTeacherPageBodies(batch)) {
            row.setKpIds(new ArrayList<>());
            row.setAssetIds(new ArrayList<>());
            rows.put(row.getId(), row);
        }
        for (var kp : questions.selectKpsForQuestions(batch)) {
            var row = rows.get(kp.getQuestionId());
            if (row != null) { row.getKpIds().add(kp.getKpId()); }
        }
        for (var asset : questions.selectAssetsForQuestions(batch)) {
            var row = rows.get(asset.questionId());
            if (row != null) { row.getAssetIds().add(asset.assetId()); }
        }
        return rows;
    }

    static Map<Long, List<ReviewModels.Fact>> facts(KbReviewMapper mapper, List<Long> ids) {
        var batch = bounded(ids);
        if (batch.isEmpty()) { return Map.of(); }
        Map<Long, List<ReviewModels.Fact>> rows = new HashMap<>();
        for (var fact : mapper.factsForQuestions(batch)) {
            rows.computeIfAbsent(fact.questionId(), k -> new ArrayList<>())
                    .add(new ReviewModels.Fact(fact.kind(), fact.identity(), fact.stamp()));
        }
        return rows;
    }

    private static List<Long> bounded(List<Long> ids) {
        if (ids.size() > 32) { throw new IllegalArgumentException("查询候选超出 32 题上限"); }
        return ids.stream().distinct().toList();
    }
}
