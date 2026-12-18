package com.ruoyi.knowledge.review;

import com.ruoyi.knowledge.mapper.KbReviewMapper;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.alibaba.fastjson2.JSON;
import com.ruoyi.knowledge.domain.KbQuestion;
import com.ruoyi.knowledge.mapper.KbQuestionMapper;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Corrupt/legacy immutable evidence is checked without any database read before paging. */
class KbReviewLineageTest {
    @Test void validFrozenChainUsesOnlyLedgerEvidence() {
        var graph = graph(4,false,false);
        assertTrue(graph.lineage.evidenceValid(graph.approvals.get("approve-1")));
        verifyNoInteractions(graph.mapper,graph.questions);
    }

    @Test void projectionIndexesBindingsOnceOnlyWhenAnApprovalHasFrozenAncestry() {
        var graph = graph(4, false, false);
        var indexed = new AtomicInteger();
        when(graph.ledger.bindings()).thenReturn(new AbstractList<>() {
            @Override public ReviewModels.ImportBinding get(int index) {
                indexed.incrementAndGet();
                return graph.bindings.get(index);
            }

            @Override public int size() { return graph.bindings.size(); }
        });
        var validate = graph.lineage.projectionEvidenceValidator(List.copyOf(graph.approvals.values()));
        assertTrue(validate.test(graph.approvals.get("approve-4")));
        assertEquals(0, indexed.get());
        assertTrue(validate.test(graph.approvals.get("approve-1")));
        assertTrue(validate.test(graph.approvals.get("approve-2")));
        assertEquals(graph.bindings.size(), indexed.get());
        verify(graph.ledger).bindings();
        verifyNoInteractions(graph.mapper, graph.questions);
    }

    @Test void cycleInFrozenApprovalGraphFailsClosedWithoutRecursingForever() {
        var graph = graph(2,true,false);
        assertFalse(graph.lineage.evidenceValid(graph.approvals.get("approve-1")));
        verifyNoInteractions(graph.mapper,graph.questions);
    }

    @Test void excessiveDepthFailsClosedAtDocumentedBoundary() {
        var boundary = graph(65,false,false);
        assertTrue(boundary.lineage.evidenceValid(boundary.approvals.get("approve-1")));
        var tooDeep = graph(66,false,false);
        assertFalse(tooDeep.lineage.evidenceValid(tooDeep.approvals.get("approve-1")));
        verifyNoInteractions(tooDeep.mapper,tooDeep.questions);
    }

    @Test void legacySingleParentBindingRemainsReadableWithoutRebinding() {
        var graph = graph(3,false,true);
        assertTrue(graph.lineage.evidenceValid(graph.approvals.get("approve-1")));
        verifyNoInteractions(graph.mapper,graph.questions);
    }

    @Test
    void signedLegacyBindingRemainsEligibleWithTheRelationshipReviewProjection() throws Exception {
        byte[] stored;
        try (var resource = getClass().getResourceAsStream("/review/legacy-frozen-import-binding.json")) {
            stored = resource.readAllBytes();
        }
        String signature = "4a7874507df97a6f742da581a766b00efd51fea969cc7acc6390dcb846a87a6e";
        assertEquals(signature, KbReviewLedger.hash(stored));
        var binding = JSON.parseObject(stored, ReviewModels.ImportBinding.class);
        assertTrue(binding.parentFreeze().question().relationshipReview().needsReview());
        assertArrayEquals(stored, JSON.toJSONBytes(binding));

        var graph = graph(2, false, false);
        var parent = binding.parentFreeze();
        var parentAfter = new ReviewModels.Snapshot("2", "1", "READY",
                KbQuestionFingerprint.content(parent.question()), parent.facts());
        var historicalParent = graph.approvals.get("approve-2");
        graph.approvals.put("approve-2", new ReviewModels.Prepared("approve-2", historicalParent.requestHash(),
                "APPROVE", historicalParent.actor(), historicalParent.reason(), ReviewPolicies.PUBLICATION,
                historicalParent.before(), parentAfter, null, null, List.of(), List.of(), List.of()));
        var historicalChild = graph.approvals.get("approve-1");
        var approval = new ReviewModels.Prepared("approve-1", historicalChild.requestHash(), "APPROVE",
                historicalChild.actor(), historicalChild.reason(), ReviewPolicies.PUBLICATION,
                historicalChild.before(), historicalChild.after(), null, null, List.of(), List.of(),
                List.of(new ReviewModels.Evidence("BINDING", binding.bindingId(), signature)));
        graph.approvals.put("approve-1", approval);
        graph.bindings.set(0, binding);

        assertTrue(graph.lineage.evidenceValid(approval));
        assertTrue(graph.lineage.projectionEvidenceValidator(List.copyOf(graph.approvals.values())).test(approval));

        for (var frozen : List.of(binding.parentFreeze(), binding.parentFreezes().get(0))) {
            frozen.question().setMissingKnowledgePointReason("Explanation for the HTTP review queue");
            frozen.question().setHasRelationshipPrimary(true);
        }
        assertArrayEquals(stored, JSON.toJSONBytes(binding));
        assertTrue(graph.lineage.evidenceValid(approval));

        for (var frozen : List.of(binding.parentFreeze(), binding.parentFreezes().get(0))) {
            frozen.question().setStemHtml("<p>Changed teaching content</p>");
        }
        assertFalse(signature.equals(KbReviewLedger.hash(JSON.toJSONBytes(binding))));
        assertFalse(graph.lineage.evidenceValid(approval));
        assertFalse(graph.lineage.projectionEvidenceValidator(List.copyOf(graph.approvals.values())).test(approval));
        verifyNoInteractions(graph.mapper, graph.questions);
    }

    @Test
    void frozenChapterNamesRetainTheirOriginalFields() {
        var chapter = new KbQuestion.ChapterName("3", "Chapter", "8");
        assertEquals("{\"id\":\"3\",\"name\":\"Chapter\"}", JSON.toJSONString(chapter));
    }

    @Test void legacyMultiParentBindingCannotInventTheMissingAuxiliaryApproval() {
        var graph = graph(3,false,true);
        var old = graph.bindings.get(0);
        var facts = new ArrayList<>(old.facts());
        facts.add(new ReviewModels.Fact("PARENT","3","auxiliary-edge"));
        var incomplete = new ReviewModels.ImportBinding(old.bindingId(),old.clientKey(),old.createBy(),old.requestFingerprint(),
                old.questionId(),old.rowVersion(),old.contentHash(),facts,null,old.parentFreeze());
        graph.bindings.set(0,incomplete);
        var previous = graph.approvals.get("approve-1");
        var after = new ReviewModels.Snapshot("1","1","READY",previous.after().contentHash(),facts);
        graph.approvals.put("approve-1",new ReviewModels.Prepared(previous.operationId(),previous.requestHash(),previous.action(),
                previous.actor(),previous.reason(),previous.policyVersion(),previous.before(),after,null,null,List.of(),List.of(),
                List.of(new ReviewModels.Evidence("BINDING",incomplete.bindingId(),KbReviewLedger.hash(JSON.toJSONBytes(incomplete))))));
        assertFalse(graph.lineage.evidenceValid(graph.approvals.get("approve-1")));
        verifyNoInteractions(graph.mapper,graph.questions);
    }

    @Test void publicationPolicyCanBeConsumedByFrozenParentEvidence() {
        var graph = graph(3, false, false);
        graph.approvals.replaceAll((key, p) -> new ReviewModels.Prepared(p.operationId(), p.requestHash(),
                p.action(), p.actor(), p.reason(), ReviewPolicies.PUBLICATION, p.before(), p.after(),
                p.granularityExceptionId(), p.reasonCategory(), p.affectedBefore(), p.affectedAfter(), p.evidence()));
        assertTrue(graph.lineage.evidenceValid(graph.approvals.get("approve-1")));
        verifyNoInteractions(graph.mapper, graph.questions);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void publicationSourcesComeFromValidatedFrozenChainAndNeverFromChangedParentFacts(boolean parentHasSource) {
        var graph = graph(3, false, false, parentHasSource);
        for (var frozen : graph.frozen) {
            Long id = Long.valueOf(frozen.questionId());
            when(graph.questions.selectById(id)).thenReturn(frozen.question());
            when(graph.mapper.facts(id)).thenReturn(frozen.facts());
        }
        when(graph.questions.selectKpIds(anyLong())).thenReturn(null);
        when(graph.questions.selectAssetIds(anyLong())).thenReturn(null);
        when(graph.mapper.importIdentityMatches(any())).thenReturn(1);
        when(graph.mapper.frozenParentMatches(anyLong(), anyLong())).thenReturn(1);
        var evidence = graph.lineage.publicationEvidence(graph.frozen.get(0).question());
        assertEquals("binding-1", evidence.bindingId());
        assertEquals(parentHasSource ? List.of("41") : List.of(), evidence.sourceIds());
        assertEquals(parentHasSource ? List.of("51") : List.of(), evidence.occurrenceIds());
        when(graph.mapper.facts(3L)).thenReturn(List.of(new ReviewModels.Fact("SOURCE", "99", "changed")));
        assertNull(graph.lineage.publicationEvidence(graph.frozen.get(0).question()));
    }

    @Test
    void frozenChildAcceptsOnlyCompatibleConfirmedRevisionsOfUsableParent() {
        var graph = graph(2, false, false);
        var oldParent = graph.approvals.get("approve-2");
        var child = graph.frozen.get(0).question();
        var parent = new KbQuestion();
        parent.setId(2L);
        parent.setRowVersion(3L);
        parent.setStatus("READY");
        parent.setCreationKind("AUTHORED");
        parent.setDifficulty("HARD");
        parent.setContentRevisionId(702L);
        var originalFacts = oldParent.after().facts();
        var finalFacts = new ArrayList<>(originalFacts);
        finalFacts.add(new ReviewModels.Fact("CONTENT", "2", "updated-difficulty"));
        var first = reviewedApproval("change-1", oldParent.operationId(), oldParent.after(),
                new ReviewModels.Snapshot("2", "2", "READY", "intermediate", originalFacts));
        var second = reviewedApproval("change-2", first.operationId(), first.after(),
                new ReviewModels.Snapshot("2", "3", "READY", KbQuestionFingerprint.content(parent), finalFacts));
        graph.approvals.put(first.operationId(), first);
        graph.approvals.put(second.operationId(), second);
        when(graph.ledger.revisionEvidence(first)).thenReturn(archived(first, 701L));
        when(graph.ledger.revisionEvidence(second)).thenReturn(archived(second, 702L));
        when(graph.mapper.facts(1L)).thenReturn(graph.frozen.get(0).facts());
        when(graph.mapper.facts(2L)).thenReturn(finalFacts);
        when(graph.questions.selectById(2L)).thenReturn(parent);
        when(graph.questions.selectKpIds(2L)).thenReturn(null);
        when(graph.questions.selectAssetIds(2L)).thenReturn(null);
        when(graph.mapper.importIdentityMatches(any())).thenReturn(1);
        when(graph.mapper.frozenParentMatches(1L, 2L)).thenReturn(1);
        when(graph.mapper.usableIds(org.mockito.ArgumentMatchers.eq(List.of(2L)), anyString())).thenReturn(List.of(2L));

        assertEquals("binding-1", graph.lineage.validBinding(child).bindingId());
        parent.setStatus("RETIRED");
        assertNull(graph.lineage.validBinding(child));
        parent.setStatus("READY");
        when(graph.mapper.usableIds(org.mockito.ArgumentMatchers.eq(List.of(2L)), anyString())).thenReturn(List.of());
        assertNull(graph.lineage.validBinding(child));
        when(graph.mapper.usableIds(org.mockito.ArgumentMatchers.eq(List.of(2L)), anyString())).thenReturn(List.of(2L));
        when(graph.ledger.terminal(first.operationId())).thenReturn(new ReviewModels.Terminal(first.operationId(), "a", "ABORTED"));
        assertNull(graph.lineage.validBinding(child));
        when(graph.ledger.terminal(first.operationId())).thenReturn(new ReviewModels.Terminal(first.operationId(), "a", "CONFIRMED"));
        var unrelated = reviewedApproval(first.operationId(), null, first.before(), first.after());
        graph.approvals.put(unrelated.operationId(), unrelated);
        when(graph.ledger.revisionEvidence(unrelated)).thenReturn(archived(unrelated, 701L));
        assertNull(graph.lineage.validBinding(child));
    }

    @Test
    void currentChildCanRequireAnOlderFreezeThanTheLatestApproval() {
        var graph = graph(2, false, false);
        var parent = graph.frozen.get(1);
        var child = graph.frozen.get(0);
        var direct = new com.ruoyi.knowledge.domain.KbDerivation();
        direct.setChildQuestionId(1L);
        when(graph.questions.selectById(1L)).thenReturn(child.question());
        when(graph.questions.selectById(2L)).thenReturn(parent.question());
        when(graph.questions.selectChildren(2L)).thenReturn(List.of(direct));
        when(graph.questions.selectKpIds(2L)).thenReturn(null);
        when(graph.questions.selectAssetIds(2L)).thenReturn(null);
        when(graph.mapper.facts(1L)).thenReturn(child.facts());
        when(graph.mapper.facts(2L)).thenReturn(parent.facts());
        when(graph.mapper.importIdentityMatches(any())).thenReturn(1);
        when(graph.mapper.frozenParentMatches(1L, 2L)).thenReturn(1);

        var approvedAtFreeze = graph.approvals.get("approve-2");
        var anotherApproval = new ReviewModels.Prepared("manual-reapproval", approvedAtFreeze.requestHash(), "APPROVE",
                "reviewer", "Manual approval", ReviewPolicies.STANDARD, approvedAtFreeze.before(),
                new ReviewModels.Snapshot("2", "3", "READY", approvedAtFreeze.after().contentHash(), parent.facts()), null);
        assertTrue(graph.lineage.preservesCurrentChildren(2L, approvedAtFreeze));
        assertFalse(graph.lineage.preservesCurrentChildren(2L, anotherApproval));
    }

    private static ReviewModels.Prepared reviewedApproval(String id, String priorId,
            ReviewModels.Snapshot before, ReviewModels.Snapshot after) {
        return new ReviewModels.Prepared(id, "a".repeat(64), "APPROVE", "material-account", ReviewedQuestionRevision.reason(priorId),
                ReviewPolicies.STANDARD, before, after, null, ReviewedQuestionRevision.CATEGORY_PREFIX + "b".repeat(64),
                List.of(), List.of(), List.of());
    }

    private static ReviewedQuestionRevision.ArchivedEvidence archived(ReviewModels.Prepared approval, long revisionId) {
        return new ReviewedQuestionRevision.ArchivedEvidence(approval.operationId(), approval.requestHash(), revisionId,
                "c".repeat(64), new ReviewedQuestionRevision.Evidence("reviewer", "1".repeat(64), "2".repeat(64), "3".repeat(64)));
    }

    private static Graph graph(int count, boolean cycle, boolean legacy) {
        return graph(count, cycle, legacy, true);
    }

    private static Graph graph(int count, boolean cycle, boolean legacy, boolean parentHasSource) {
        var ledger = mock(KbReviewLedger.class);
        var mapper = mock(KbReviewMapper.class);
        var questions = mock(KbQuestionMapper.class);
        Map<String,ReviewModels.Prepared> approvals = new HashMap<>();
        List<ReviewModels.ImportBinding> bindings = new ArrayList<>();
        List<ReviewModels.ParentFreeze> frozen = new ArrayList<>();
        for (int index=0;index<count;index++) {
            boolean hasParent = cycle || index+1<count;
            String id = Integer.toString(index+1);
            var question = new KbQuestion();question.setId((long)index+1);question.setRowVersion(1L);
            question.setCreationKind(hasParent?"DERIVED":"AUTHORED");
            List<ReviewModels.Fact> facts = List.of();
            if (hasParent) {
                facts = List.of(new ReviewModels.Fact("PARENT", Integer.toString((index + 1) % count + 1), "frozen-edge"));
            } else if (parentHasSource) {
                facts = List.of(new ReviewModels.Fact("SOURCE", "41", "source-snapshot"),
                        new ReviewModels.Fact("OCCURRENCE", "51", "occurrence-snapshot"));
            }
            String content = KbQuestionFingerprint.content(question);
            frozen.add(new ReviewModels.ParentFreeze(id,"1",KbReviewLedger.hash(JSON.toJSONBytes(List.of(content,facts))),
                    "approve-"+id,question,facts));
        }
        for (int index=0;index<count;index++) {
            var value = frozen.get(index);
            boolean hasParent = cycle || index+1<count;
            List<ReviewModels.Evidence> evidence = List.of();
            String content = KbQuestionFingerprint.content(value.question());
            if (hasParent) {
                var parent = frozen.get((index+1)%count);
                var binding = new ReviewModels.ImportBinding("binding-"+value.questionId(),"key-"+value.questionId(),"teacher","f".repeat(64),
                        value.questionId(),"0",content,value.facts(),null,parent,legacy?null:List.of(parent));
                bindings.add(binding);
                evidence = List.of(new ReviewModels.Evidence("BINDING",binding.bindingId(),KbReviewLedger.hash(JSON.toJSONBytes(binding))));
            }
            var before = new ReviewModels.Snapshot(value.questionId(),"0","DRAFT",content,value.facts());
            var after = new ReviewModels.Snapshot(value.questionId(),"1","READY",content,value.facts());
            approvals.put(value.approvalOperationId(),new ReviewModels.Prepared(value.approvalOperationId(),"a".repeat(64),"APPROVE",
                    "teacher","approved",KbReviewService.POLICY,before,after,null,null,List.of(),List.of(),evidence));
        }
        when(ledger.operations()).thenAnswer(call -> List.copyOf(approvals.values()));
        when(ledger.bindings()).thenReturn(bindings);
        when(ledger.prepared(anyString())).thenAnswer(call -> approvals.get(call.getArgument(0)));
        when(ledger.terminal(anyString())).thenAnswer(call -> new ReviewModels.Terminal(call.getArgument(0),"a".repeat(64),"CONFIRMED"));
        return new Graph(new KbReviewLineage(ledger,mapper,questions),ledger,mapper,questions,approvals,bindings,frozen);
    }

    private record Graph(KbReviewLineage lineage,KbReviewLedger ledger,KbReviewMapper mapper,KbQuestionMapper questions,
            Map<String,ReviewModels.Prepared> approvals,List<ReviewModels.ImportBinding> bindings,
            List<ReviewModels.ParentFreeze> frozen) { }
}
