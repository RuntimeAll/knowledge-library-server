package com.ruoyi.knowledge.importing;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.domain.KbQuestion;
import com.ruoyi.knowledge.html.KbHtmlCodec;
import com.ruoyi.knowledge.importing.mapper.QuestionV2Mapper;
import com.ruoyi.knowledge.importing.mapper.ReviewedQuestionRevisionMapper;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

class ReviewedQuestionRevisionWriterTest {
    @Test
    void legacyArticleAndOrderedStructuredRelationsSurviveSharedFirstRevision() {
        var mapper = mock(ReviewedQuestionRevisionMapper.class);
        var relations = mock(QuestionV2Mapper.class);
        when(relations.countPointsBySubject(List.of(4L, 9L), "MATH")).thenReturn(2);
        when(relations.countChaptersBySubject(List.of(13L), "MATH")).thenReturn(1);
        var writer = new ReviewedQuestionRevisionWriter(mapper, relations, mock(QuestionSharedContentService.class),
                new KbHtmlCodec());
        var legacy = new KbQuestion();
        legacy.setId(41L);
        legacy.setRowVersion(9L);
        legacy.setCreationKind("EXTRACTED");
        legacy.setStatus("READY");
        legacy.setSubject("MATH");
        legacy.setQuestionType("SOLVING");
        legacy.setContentKind("EXERCISE");
        legacy.setUnitKind("SINGLE");
        legacy.setKpIds(List.of(4L, 9L));
        legacy.setAssetIds(List.of(17L));
        legacy.setStemHtml("<p>原题</p><img src=\"kb-asset:17\" data-asset-id=\"17\">");
        legacy.setAnswerHtml("<p>甲</p>\n");
        var patch = (ObjectNode) QuestionV2Validator.JSON.readTree("""
                {"difficulty":"MEDIUM","kpIds":["4","9"],"primaryKpId":"4",
                 "chapterRefs":[{"nodeId":"13","role":"PRIMARY"}]}
                """);
        var candidate = writer.candidate(legacy, patch);
        assertEquals("kb-question-records/v2", candidate.canonical().path("schemaVersion").asString());
        assertEquals(legacy.getStemHtml(), candidate.canonical().path("stemHtml").asString());
        assertEquals(legacy.getAnswerHtml(), candidate.answer());
        assertEquals("4", candidate.canonical().path("metadata").path("primaryKpId").asString());
        assertEquals("13", candidate.canonical().path("metadata").path("chapterRefs").get(0).path("nodeId").asString());
        assertEquals("10", candidate.canonical().path("rowVersion").asString());
        when(mapper.write(41L, 9L, candidate.canonical().toString(), "MEDIUM", legacy.getAnswerHtml(), null, "materials"))
                .thenReturn(1);
        writer.stage(legacy, candidate, "materials");
        verify(relations, never()).clearPublicPoints(41L);
        assertThrows(ServiceException.class,
                () -> writer.candidate(legacy, JsonNodeFactory.instance.objectNode().put("stemHtml", "<p>不同题</p>")));
        assertThrows(ServiceException.class,
                () -> writer.candidate(legacy, patch.deepCopy().put("answerHtml", "<img src=\"https://example.invalid/image\">")));
    }
}
