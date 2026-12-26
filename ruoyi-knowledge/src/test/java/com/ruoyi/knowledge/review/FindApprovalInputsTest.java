package com.ruoyi.knowledge.review;

import com.ruoyi.knowledge.domain.KbQuestion;
import com.ruoyi.knowledge.domain.KbQuestionKp;
import com.ruoyi.knowledge.mapper.KbQuestionMapper;
import com.ruoyi.knowledge.mapper.KbReviewMapper;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.scripting.defaults.DefaultParameterHandler;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.Test;

import java.sql.PreparedStatement;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class FindApprovalInputsTest {
    @Test
    void mybatisBindsEveryOwnerAndKeepsTheSingleQuestionFactOrder() throws Exception {
        var configuration = new Configuration();
        var resource = "mapper/knowledge/KbReviewMapper.xml";
        try (var input = getClass().getClassLoader().getResourceAsStream(resource)) {
            new XMLMapperBuilder(input, configuration, resource, configuration.getSqlFragments()).parse();
        }
        String mapper = KbReviewMapper.class.getName() + ".";
        var one = configuration.getMappedStatement(mapper + "facts");
        var many = configuration.getMappedStatement(mapper + "factsForQuestions");
        var params = Map.of("ids", List.of(29L, 44L));
        var first = one.getBoundSql(29L);
        var all = many.getBoundSql(params);
        assertEquals(10, first.getParameterMappings().size());
        assertEquals(20, all.getParameterMappings().size());
        var singleStatement = mock(PreparedStatement.class);
        var batchStatement = mock(PreparedStatement.class);
        new DefaultParameterHandler(one, 29L, first).setParameters(singleStatement);
        new DefaultParameterHandler(many, params, all).setParameters(batchStatement);
        for (int i = 1; i <= 10; i++) {
            verify(singleStatement).setLong(i, 29L);
            verify(batchStatement).setLong(i * 2 - 1, 29L);
            verify(batchStatement).setLong(i * 2, 44L);
        }
        String single = first.getSql().replaceAll("\\s+", "");
        String batch = all.getSql().replaceAll("\\s+", "");
        assertTrue(single.endsWith("ORDERBYkind,identity,stamp"));
        assertTrue(batch.endsWith("ORDERBYquestionId,kind,identity,stamp"));
        assertEquals(single, batch.replace("IN(?,?)", "=?").replace("questionId,kind", "kind"));
        assertEquals(KbReviewMapper.QuestionFact.class, many.getResultMaps().get(0).getType());
    }

    @Test
    void preservesSortedInputsSharedFactsAndMissingRowsWithoutIndividualQueries() {
        var questions = mock(KbQuestionMapper.class);
        var mapper = mock(KbReviewMapper.class);
        var request = List.of(29L, 44L, 29L, 62L);
        var ids = List.of(29L, 44L, 62L);
        var first = new KbQuestion();
        first.setId(29L);
        var second = new KbQuestion();
        second.setId(44L);
        when(questions.selectTeacherPageBodies(ids)).thenReturn(List.of(second, first));
        when(questions.selectKpsForQuestions(ids)).thenReturn(List.of(kp(29L, 2L), kp(29L, 9L), kp(44L, 2L)));
        when(questions.selectAssetsForQuestions(ids)).thenReturn(List.of(new ReviewModels.QuestionAsset(44L, 13L)));
        when(mapper.factsForQuestions(ids)).thenReturn(List.of(
                new KbReviewMapper.QuestionFact(29L, "KP", "2", "same"),
                new KbReviewMapper.QuestionFact(29L, "KP", "9", "next"),
                new KbReviewMapper.QuestionFact(44L, "KP", "2", "same")));
        var rows = FindApprovalInputs.load(questions, request);
        var facts = FindApprovalInputs.facts(mapper, request);
        assertEquals(Map.of(29L, first, 44L, second), rows);
        assertEquals(List.of(2L, 9L), first.getKpIds());
        assertEquals(List.of(2L), second.getKpIds());
        assertEquals(List.of(), first.getAssetIds());
        assertEquals(List.of(13L), second.getAssetIds());
        var shared = new ReviewModels.Fact("KP", "2", "same");
        assertEquals(List.of(shared, new ReviewModels.Fact("KP", "9", "next")), facts.get(29L));
        assertEquals(List.of(shared), facts.get(44L));
        verify(questions).selectTeacherPageBodies(ids);
        verify(questions).selectKpsForQuestions(ids);
        verify(questions).selectAssetsForQuestions(ids);
        verify(mapper).factsForQuestions(ids);
        verifyNoMoreInteractions(questions, mapper);
    }

    @Test
    void emptyOrOversizedRequestsDoNotQuery() {
        var questions = mock(KbQuestionMapper.class);
        var mapper = mock(KbReviewMapper.class);
        assertTrue(FindApprovalInputs.load(questions, List.of()).isEmpty());
        assertTrue(FindApprovalInputs.facts(mapper, List.of()).isEmpty());
        var oversized = Collections.nCopies(33, 11L);
        assertThrows(IllegalArgumentException.class, () -> FindApprovalInputs.load(questions, oversized));
        assertThrows(IllegalArgumentException.class, () -> FindApprovalInputs.facts(mapper, oversized));
        verifyNoInteractions(questions, mapper);
    }

    private static KbQuestionKp kp(Long owner, Long id) {
        var kp = new KbQuestionKp();
        kp.setQuestionId(owner);
        kp.setKpId(id);
        return kp;
    }
}
