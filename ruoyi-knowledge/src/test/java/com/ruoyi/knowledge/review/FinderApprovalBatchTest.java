package com.ruoyi.knowledge.review;

import com.alibaba.fastjson2.JSON;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.domain.KbQuestion;
import com.ruoyi.knowledge.domain.KbQuestionKp;
import com.ruoyi.knowledge.mapper.KbQuestionMapper;
import com.ruoyi.knowledge.mapper.KbReviewMapper;
import com.ruoyi.knowledge.review.ReviewModels.Fact;
import com.ruoyi.knowledge.review.ReviewModels.Prepared;
import com.ruoyi.knowledge.review.ReviewModels.Snapshot;
import com.ruoyi.knowledge.review.ReviewModels.Terminal;
import com.ruoyi.knowledge.service.impl.KnowledgeDictionary;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.transaction.PlatformTransactionManager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class FinderApprovalBatchTest {
    private final KbReviewLedger ledger = mock(KbReviewLedger.class);
    private final KbQuestionMapper questions = mock(KbQuestionMapper.class);
    private final KbReviewMapper mapper = mock(KbReviewMapper.class);
    private final KbReviewProofs proofs = mock(KbReviewProofs.class);
    private final KbReviewGate gate = new KbReviewGate();
    private final KnowledgeDictionary dictionary = mock(KnowledgeDictionary.class);
    private final KbReviewService reviews = new KbReviewService(ledger, gate, questions, mapper,
            dictionary, proofs, mock(PlatformTransactionManager.class), true);
    private final Map<Long, KbQuestion> rows = new HashMap<>();
    private final Map<Long, List<Fact>> facts = new HashMap<>();
    private final List<Prepared> operations = new ArrayList<>();
    private final Set<String> invalid = new HashSet<>();

    private void approve(KbQuestion row, String version, String operation) {
        var after = new Snapshot(row.getId().toString(), version, "READY",
                KbQuestionFingerprint.content(row), facts.get(row.getId()));
        operations.add(new Prepared(operation, "request", "APPROVE", "tester", "fixture",
                KbReviewService.POLICY, null, after, null));
        when(ledger.terminal(operation)).thenReturn(new Terminal(operation, "prepared", "CONFIRMED"));
    }

    private List<Long> prepare(int count) {
        var ids = LongStream.rangeClosed(1, count).boxed().toList();
        for (Long id : ids) {
            var row = new KbQuestion();
            row.setId(id);
            row.setRowVersion(1L);
            row.setStatus("READY");
            row.setSubject("MATH");
            row.setQuestionType("FILL");
            row.setContentKind("EXERCISE");
            row.setLayoutMode("PLAIN");
            row.setLayoutNote("");
            row.setUnitKind("SINGLE");
            row.setItemCount(1);
            row.setPaginationMode("FLOW");
            row.setStemHtml("<p>" + id + " + 2 = ?</p>");
            row.setKpIds(List.of(id));
            row.setAssetIds(List.of(id + 50L));
            rows.put(id, row);
            facts.put(id, List.of(new Fact("SOURCE", id.toString(), "stamp")));
            approve(row, "1", "op" + id);
        }
        when(ledger.operations()).thenReturn(operations);
        when(proofs.projectionEvidenceValidator(anyList())).thenReturn(p -> !invalid.contains(p.operationId()));
        when(mapper.usableIds(anyList(), anyString())).thenReturn(ids);
        return ids;
    }

    private Map<Long, KbQuestion> read(List<Long> ids) {
        var links = new ArrayList<KbQuestionKp>();
        var assets = new ArrayList<ReviewModels.QuestionAsset>();
        var stamps = new ArrayList<KbReviewMapper.QuestionFact>();
        for (Long id : ids) {
            var link = new KbQuestionKp();
            link.setQuestionId(id);
            link.setKpId(id);
            links.add(link);
            assets.add(new ReviewModels.QuestionAsset(id, id + 50L));
            for (var fact : facts.get(id)) {
                stamps.add(new KbReviewMapper.QuestionFact(id, fact.kind(), fact.identity(), fact.stamp()));
            }
        }
        when(questions.selectTeacherPageBodies(ids)).thenReturn(ids.stream().map(rows::get).toList());
        when(questions.selectKpsForQuestions(ids)).thenReturn(links);
        when(questions.selectAssetsForQuestions(ids)).thenReturn(assets);
        when(mapper.factsForQuestions(ids)).thenReturn(stamps);
        gate.enter();
        try {
            return reviews.finderQuestions(ids);
        } finally {
            gate.leave();
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {12, 32})
    void scansLedgerOnceAndReturnsTheSameBasisAsDetail(int size) {
        var ids = prepare(size);
        var found = read(ids);
        assertEquals(Set.copyOf(ids), found.keySet());
        for (var op : operations) {
            var after = op.after();
            var basis = KbReviewLedger.hash(JSON.toJSONBytes(List.of(after.contentHash(), after.facts())));
            assertEquals(basis, found.get(Long.valueOf(after.questionId())).getContentHash());
        }
        verify(dictionary).validate("kb_subject", "MATH", "学科");
        verify(dictionary).validate("kb_question_type", "FILL", "题型");
        verify(ledger).operations();
        verify(ledger, times(size)).terminal(anyString());
        verify(mapper).usableIds(anyList(), anyString());
        verify(mapper).factsForQuestions(ids);
        verify(questions).selectTeacherPageBodies(ids);
        verify(questions).selectKpsForQuestions(ids);
        verify(questions).selectAssetsForQuestions(ids);
        verify(mapper, never()).impact(any());
        verify(mapper, never()).facts(any());
        verify(questions, never()).selectById(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"kb_subject", "kb_question_type"})
    void retiredClassificationCannotLeakThroughApproval(String type) {
        var ids = prepare(12);
        org.mockito.Mockito.doThrow(new ServiceException("disabled", 400)).when(dictionary)
                .validate(org.mockito.ArgumentMatchers.eq(type), anyString(), anyString());
        assertEquals(Map.of(), read(ids));
        verify(dictionary).validate(org.mockito.ArgumentMatchers.eq(type), anyString(), anyString());
    }

    @Test
    void refusesStaleRowsEvenWhenTheBroadQueryStillContainsThem() {
        var ids = prepare(9);
        rows.get(2L).setStatus("DRAFT");
        rows.get(3L).setRowVersion(2L);
        rows.get(4L).setStemHtml("<p>changed</p>");
        facts.put(5L, List.of(new Fact("SOURCE", "5", "changed")));
        invalid.add("op6");
        when(ledger.terminal("op7")).thenReturn(new Terminal("op7", "prepared", "ABORTED"));
        approve(rows.get(9L), "2", "newer");
        invalid.add("newer");
        when(mapper.usableIds(anyList(), anyString())).thenReturn(ids.stream().filter(id -> id != 8L).toList());
        assertEquals(Set.of(1L), read(ids).keySet());
    }

    @Test
    void legacyLayoutCannotChangeTheApprovedFingerprint() {
        var ids = prepare(2);
        rows.get(2L).setLayoutMode(null);
        rows.get(2L).setRowVersion(2L);
        approve(rows.get(2L), "2", "without-layout");
        assertEquals(Set.of(1L), read(ids).keySet());
    }

    @Test
    void requiresGateAndRejectsOversizedWindowBeforeLedgerRead() {
        assertThrows(IllegalStateException.class, () -> reviews.finderQuestions(List.of(1L)));
        assertThrows(IllegalArgumentException.class, () -> reviews.finderQuestions(LongStream.rangeClosed(1, 33).boxed().toList()));
        verify(ledger, never()).operations();
    }

    @Test
    void rejectsUnresolvedLedger() {
        var ids = prepare(2);
        when(ledger.terminal("op2")).thenReturn(null);
        assertEquals(503, assertThrows(ServiceException.class, () -> read(ids)).getCode());
    }

    @Test
    void refusesMixedGenerationsEvenWithValidApprovals() {
        var ids = prepare(2);
        when(ledger.generation()).thenReturn(8L, 9L);
        assertEquals(503, assertThrows(ServiceException.class, () -> read(ids)).getCode());
    }
}
