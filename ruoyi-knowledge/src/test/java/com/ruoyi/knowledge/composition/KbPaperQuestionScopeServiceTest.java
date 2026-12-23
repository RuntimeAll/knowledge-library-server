package com.ruoyi.knowledge.composition;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.composition.KbPaperQuestionScopeService.Query;
import com.ruoyi.knowledge.composition.KbPaperQuestionScopeService.Scope;
import com.ruoyi.knowledge.domain.KbQuestion;
import com.ruoyi.knowledge.html.KbHtmlCodec;
import com.ruoyi.knowledge.importing.KbCurrentPartProjection;
import com.ruoyi.knowledge.importing.mapper.QuestionSharedContentMapper;
import com.ruoyi.knowledge.mapper.KbQuestionMapper;
import com.ruoyi.knowledge.review.KbReviewService;
import com.ruoyi.knowledge.review.ReviewModels.Readiness;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class KbPaperQuestionScopeServiceTest {
    private static final String HASH = "a".repeat(64);
    private static final String COMMON = "<p>共用读数表<img src=\"kb-asset:11\" data-asset-id=\"11\"></p>";
    private static final String P1 = "<p>第一小问<img src=\"kb-asset:12\" data-asset-id=\"12\"></p>";
    private static final String P2 = "<p>第二小问</p><ol><li><strong>A. </strong>甲</li><li><strong>B. </strong>乙</li></ol>";
    private static final String STEM = COMMON + "<div data-kb-role=\"group\" data-columns=\"1\">"
            + "<div data-item-key=\"P1\">" + P1 + "</div><div data-item-key=\"P2\">" + P2 + "</div></div>";
    private static final String RECORD = JSON.toJSONString(JSONObject.of("stemHtml", COMMON, "items", List.of(
            JSONObject.of("key", "P1", "stemHtml", P1, "answerHtml", "答案一"),
            JSONObject.of("key", "P2", "stemHtml", "<p>第二小问</p>", "answerHtml", "答案二",
                    "options", List.of(JSONObject.of("key","A","text","甲"), JSONObject.of("key","B","text","乙"))))));
    private final KbCompositionService compositions = mock(KbCompositionService.class);
    private final KbQuestionMapper questions = mock(KbQuestionMapper.class);
    private final KbReviewService reviews = mock(KbReviewService.class);
    private final QuestionSharedContentMapper content = mock(QuestionSharedContentMapper.class);
    private final KbPaperQuestionScopeService service = new KbPaperQuestionScopeService(compositions, questions,
            reviews, new KbCurrentPartProjection(content, new KbHtmlCodec()));
    private final KbQuestion question = new KbQuestion();
    private final JSONObject paper = JSON.parseObject("""
            {"schemaVersion":"kb-composition/v2","compositionId":"8","structureVersion":3,
             "type":"EXAM","title":"试卷","scoringMode":"NONE","status":"FINALIZED",
             "nodes":[{"nodeId":"r","sortOrder":1,"level":"ROOT","title":"全卷"},
                      {"nodeId":"s","sortOrder":24,"parentId":"r","level":"SECTION","title":"尾题"}],
             "slots":[{"slotId":"s25","seq":2,"nodeId":"s","questionId":"9"},
                      {"slotId":"s24","seq":1,"nodeId":"s","questionId":"9"}]}
            """);

    @BeforeEach void setup() {
        for (int n = 1; n <= 23; n++) {
            paper.getJSONArray("slots").add(JSONObject.of("slotId", "s" + n, "seq", n, "nodeId", "r",
                    "questionId", String.valueOf(100 + n)));
        }
        when(compositions.version(8, 3)).thenReturn(paper);
        question.setId(9L);
        question.setRowVersion(7L);
        question.setStatus("READY");
        question.setStemHtml(STEM);
        question.setAnswerHtml("<p>不可返回答案</p>");
        question.setAnalysisHtml("<p>不可返回解析</p>");
        question.setV2RecordJson(RECORD);
        question.setContentRevisionId(44L);
        when(questions.selectById(9L)).thenReturn(question);
        when(questions.selectAssetIds(9L)).thenReturn(List.of(11L, 12L, 13L));
        when(content.publicHead(9L)).thenReturn(new QuestionSharedContentMapper.Head(20, 44L, "other", null, null, null));
        when(content.revision(20, 44)).thenReturn(RECORD);
        when(reviews.contentHash(question)).thenReturn(HASH);
        when(reviews.readiness(9L)).thenReturn(readiness("7", true));
    }

    private Readiness readiness(String row, boolean eligible) {
        return new Readiness("9", row, "READY", eligible, false, "standard", List.of(), null, null, HASH, null);
    }

    private Scope read(String slot, String part) {
        return service.read(8, 3, new Query(slot, part, null, null, null, null));
    }

    private void blocked(Scope result, String reason) {
        assertEquals("POSITION_ONLY", result.scope());
        assertFalse(result.usable());
        assertEquals(List.of(reason), result.missing());
        assertNull(result.stemHtml());
        assertNull(result.partHtml());
        assertNull(result.partKey());
        assertNull(result.contentRevisionId());
        assertTrue(result.assetIds().isEmpty());
        assertTrue(result.partKeys().isEmpty());
    }

    @Test void ordersByTreeRegardlessOfArrayOrderAndDoesNotMergeRepeatedQuestions() {
        var first = read("s24", null);
        var second = read("s25", null);
        assertEquals(24, first.number());
        assertEquals(25, second.number());
        assertEquals("9", first.questionId());
        assertEquals(first.questionId(), second.questionId());
        assertNotEquals(first.slotId(), second.slotId());
        assertEquals("CURRENT_QUESTION", second.scope());
        assertEquals(List.of("P1", "P2"), second.partKeys());
        assertEquals(List.of("11", "12"), second.assetIds());
        assertEquals(STEM, second.stemHtml());
        assertNull(second.partHtml());
        assertFalse(JSON.toJSONString(second).contains("答案"));
        assertFalse(JSON.toJSONString(second).contains("解析"));
    }

    @Test void partPreservesCommonFigureAndSelectedOptionsWithoutFirstQuestionOrAnswerAssets() {
        var result = service.read(8, 3, new Query("s25", "P2", "9", "7", "44", HASH));
        assertEquals("CURRENT_PART", result.scope());
        assertTrue(result.eligible() && result.usable());
        assertEquals("P2", result.partKey());
        assertEquals(COMMON, result.stemHtml());
        assertEquals(P2, result.partHtml());
        assertEquals(List.of("11"), result.assetIds());
        assertEquals("44", result.contentRevisionId());
        assertEquals("7", result.rowVersion());
        assertEquals(HASH, result.contentHash());
        assertFalse(JSON.toJSONString(result).contains("第一小问"));
        assertFalse(JSON.toJSONString(result).contains("答案"));
    }

    @Test void indentedIntakeHtmlAndVisibleChoicesStillProject() {
        question.setStemHtml(org.jsoup.Jsoup.parseBodyFragment(STEM).body().html());
        var scope = read("s25", "P2");
        assertEquals("CURRENT_PART", scope.scope());
        assertEquals(COMMON, scope.stemHtml().strip());
        assertTrue(scope.partHtml().contains("第二小问"));
        assertTrue(scope.partHtml().contains("<strong>B. </strong>乙"));
        question.setStemHtml(STEM.replace("乙", "丙"));
        blocked(read("s25", "P2"), "PART_PROJECTION_INVALID");
    }

    @Test void absentSlotNeverFallsBackToNumberOrQuestion() {
        assertEquals(404, assertThrows(ServiceException.class, () -> read("s26", null)).getCode());
        verifyNoInteractions(questions, reviews, content);
    }

    @Test void neverUsesAnotherPaperVersion() {
        paper.put("structureVersion", 4);
        assertEquals(409, assertThrows(ServiceException.class, () -> read("s25", null)).getCode());
        verifyNoInteractions(questions, reviews, content);
    }

    @Test void cannotSwitchToAnotherQuestionOrSilentlyUpgrade() {
        blocked(service.read(8, 3, new Query("s25", null, "10", null, null, null)), "QUESTION_MISMATCH");
        verifyNoInteractions(questions);
        blocked(service.read(8, 3, new Query("s25", null, null, "6", null, null)), "ROW_VERSION_CHANGED");
        blocked(service.read(8, 3, new Query("s25", null, null, null, "40", null)), "CONTENT_REVISION_CHANGED");
        blocked(service.read(8, 3, new Query("s25", null, null, null, null, "b".repeat(64))), "CONTENT_HASH_CHANGED");
        verifyNoInteractions(content);
    }

    @Test void ordinaryWholeDoesNotFetchPartHistoryOrInventPartKeysFromNumbering() {
        question.setStemHtml("<p>（1）口算（2）估算</p>");
        question.setV2RecordJson(null);
        var result = read("s25", null);
        assertEquals("CURRENT_QUESTION", result.scope());
        assertTrue(result.partKeys().isEmpty());
        assertTrue(result.assetIds().isEmpty());
        assertEquals(question.getStemHtml(), result.stemHtml());
        blocked(read("s25", "P2"), "PART_NOT_FOUND");
        verifyNoInteractions(content);
    }

    @Test void legacyApprovedWholeStillWorksWithoutPretendingToHavePartRevisions() {
        question.setContentRevisionId(null);
        var whole = read("s24", null);
        assertEquals("CURRENT_QUESTION", whole.scope());
        assertTrue(whole.usable());
        assertNull(whole.contentRevisionId());
        assertTrue(whole.partKeys().isEmpty());
        blocked(read("s24", "P2"), "CONTENT_REVISION_MISSING");
        verifyNoInteractions(content);
    }

    @Test void missingQuestionIsOnlyAPosition() {
        when(questions.selectById(9L)).thenReturn(null);
        blocked(read("s24", null), "QUESTION_UNAVAILABLE");
        verifyNoInteractions(reviews, content);
    }

    @Test void reviewRequiresMatchingVersionAndEligibility() {
        when(reviews.readiness(9L)).thenReturn(readiness("8", true));
        blocked(read("s25", null), "READINESS_MISMATCH");
        when(reviews.readiness(9L)).thenReturn(readiness("7", false));
        blocked(read("s25", null), "QUESTION_NOT_ELIGIBLE");
        verifyNoInteractions(content);
    }

    @Test void neverFallsBackFromUnknownPartOrDriftingSnapshot() {
        blocked(read("s25", "p2"), "PART_NOT_FOUND");
        when(content.revision(20, 44)).thenReturn(RECORD.replace("第二小问", "另一问"));
        blocked(read("s25", "P2"), "PART_PROJECTION_INVALID");
    }

    @Test void missingCommonFigureOrContaminatedStemBlocksProjection() {
        when(questions.selectAssetIds(9L)).thenReturn(List.of(12L, 13L));
        blocked(read("s25", "P2"), "PART_PROJECTION_INVALID");
        question.setStemHtml(STEM + "<section data-part=\"answer\">答案</section>");
        blocked(read("s25", null), "PART_PROJECTION_INVALID");
    }

    @Test void revisedRecordMustMatchCurrentPublicHead() {
        when(content.publicHead(9L)).thenReturn(new QuestionSharedContentMapper.Head(20, 45L, "other", null, null, null));
        blocked(read("s25", "P2"), "CONTENT_REVISION_CHANGED");
        verify(content, never()).revision(anyLong(), anyLong());
    }
}
