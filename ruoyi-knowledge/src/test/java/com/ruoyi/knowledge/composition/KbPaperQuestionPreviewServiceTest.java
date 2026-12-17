package com.ruoyi.knowledge.composition;

import com.alibaba.fastjson2.JSON;
import com.ruoyi.knowledge.domain.KbQuestion;
import com.ruoyi.knowledge.mapper.KbPaperQuestionPreviewMapper;
import com.ruoyi.knowledge.mapper.KbQuestionMapper;
import com.ruoyi.knowledge.review.KbReviewService;
import com.ruoyi.knowledge.review.ReviewModels.QuestionAsset;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class KbPaperQuestionPreviewServiceTest {
    private final KbCompositionService compositions = mock(KbCompositionService.class);
    private final KbPaperQuestionPreviewMapper papers = mock(KbPaperQuestionPreviewMapper.class);
    private final KbQuestionMapper questions = mock(KbQuestionMapper.class);
    private final KbReviewService reviews = mock(KbReviewService.class);
    private final KbPaperQuestionPreviewService previews =
            new KbPaperQuestionPreviewService(compositions, papers, questions, reviews);

    @Test
    void registeredPaperShowsDraftStemAndAssetButLeavesReuseGated() {
        var draft = question(7, "DRAFT");
        var ready = question(8, "READY");
        var removed = question(9, "DELETED");
        when(compositions.version(21, 2)).thenReturn(JSON.parseObject("""
                {"type":"EXAM","slots":[{"questionId":"7"},{"questionId":"8"},{"questionId":"9"}]}
                """));
        when(papers.hasCataloguedExamSource(21, 2)).thenReturn(true);
        when(questions.selectTeacherPageBodies(List.of(7L, 8L, 9L))).thenReturn(List.of(ready, draft, removed));
        when(questions.selectTeacherPageIds(any())).thenReturn(List.of(8L));
        when(questions.selectAssetsForQuestions(List.of(7L, 8L))).thenReturn(List.of(new QuestionAsset(7L, 12L)));

        var rows = previews.read(21, 2).questions();
        assertEquals(List.of("7", "8"), rows.stream().map(KbPaperQuestionPreviewService.Stem::id).toList());
        assertFalse(rows.get(0).reusable());
        assertEquals(List.of("12"), rows.get(0).assetIds());
        assertTrue(rows.get(1).reusable());
        assertFalse(JSON.toJSONString(rows).contains("private example"));
    }

    @Test
    void unregisteredPaperCannotUsePreviewToReadDrafts() {
        when(compositions.version(21, 1)).thenReturn(JSON.parseObject("""
                {"type":"EXAM","slots":[{"questionId":"7"}]}
                """));
        when(questions.selectTeacherPageBodies(List.of(7L))).thenReturn(List.of(question(7, "DRAFT")));
        assertTrue(previews.read(21, 1).questions().isEmpty());
        verify(questions, never()).selectAssetsForQuestions(any());
    }

    private KbQuestion question(long id, String status) {
        var question = new KbQuestion();
        question.setId(id);
        question.setRowVersion(1L);
        question.setStatus(status);
        question.setSubject("MATH");
        question.setQuestionType("FILL");
        question.setStemHtml("<p>示例题面</p>");
        question.setAnswerHtml("<p>private example</p>");
        return question;
    }
}
