package com.ruoyi.knowledge.solution;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.domain.KbQuestion;
import com.ruoyi.knowledge.importing.KbCurrentPartProjection;
import com.ruoyi.knowledge.search.QuestionFinder;
import com.ruoyi.knowledge.search.index.SearchIndex;
import com.ruoyi.knowledge.service.IKbQuestionService;
import com.ruoyi.knowledge.solution.SolutionContract.Actor;
import com.ruoyi.knowledge.solution.SolutionContract.Link;
import com.ruoyi.knowledge.solution.SolutionContract.Pin;
import com.ruoyi.knowledge.solution.SolutionContract.Review;
import com.ruoyi.knowledge.solution.SolutionContract.Save;
import com.ruoyi.knowledge.solution.SolutionContract.Step;
import com.ruoyi.knowledge.solution.SolutionLedger.Entry;
import com.ruoyi.knowledge.solution.SolutionLedger.Evidence;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.dao.QueryTimeoutException;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class SolutionServiceTest {
    private static final Pin PIN = new Pin("9", "0", "44", "a".repeat(64), "b", List.of());
    private static final Actor OWNER = new Actor(7, "first", true, true, false);
    private static final Actor OTHER = new Actor(8, "second", true, true, false);
    private static final Actor VIEWER = new Actor(9, "viewer", false, false, false);
    private static final List<Step> STEPS = List.of(new Step("s1", "核进位"));
    private static final Save SAVE = new Save(PIN, "carry", 0, STEPS, "实价123元", "solve-1", List.of(), List.of());
    private static final Review REVIEW = new Review(PIN, "carry", 1, "VERIFIED", "independent-1");
    private static final Entry ROW = new Entry(27, "b", "carry", 1, STEPS, "实价123元", "first", "PENDING",
            new Evidence("solve-1", "7", PIN, List.of()), null, List.of());
    private final QuestionFinder finder = mock(QuestionFinder.class);
    private final SolutionLedger ledger = mock(SolutionLedger.class);
    private final SearchIndex index = mock(SearchIndex.class);
    private final SolutionService service = new SolutionService(ledger, finder, index);
    private final IKbQuestionService questions = mock(IKbQuestionService.class);
    private final ImpactQueries queries = mock(ImpactQueries.class);
    private final RevisionImpact impacts = new RevisionImpact(questions, mock(KbCurrentPartProjection.class), queries);

    private void prepare() {
        when(ledger.scope(PIN, false)).thenReturn(new SolutionLedger.Scope("MATH", "READY"));
        when(ledger.scope(PIN, true)).thenReturn(new SolutionLedger.Scope("MATH", "READY"));
        when(finder.detail(PIN.asRequest())).thenReturn(new Object());
        when(ledger.latest(PIN, "MATH")).thenReturn(List.of(ROW));
    }

    private void rejected(int expected, Runnable operation) {
        assertEquals(expected, assertThrows(ServiceException.class, operation::run).getCode());
    }

    @Test
    void readOnlyPermissionsDoNotStartTransactionWork() {
        rejected(403, () -> service.save(9, SAVE, VIEWER));
        rejected(403, () -> service.review(9, 27, REVIEW, VIEWER));
        verifyNoInteractions(finder, ledger, index);
    }

    @Test
    void onlyTheEditingAuthorCanRetainDraftEvidenceAndReviewStillRequiresReady() {
        prepare();
        var scope = new SolutionLedger.Scope("MATH", "DRAFT");
        when(ledger.scope(PIN, false)).thenReturn(scope);
        when(ledger.scope(PIN, true)).thenReturn(scope);
        when(finder.matchesOwnDraft(PIN.asRequest(), OWNER.name())).thenReturn(true);
        var result = service.read(9, PIN, OWNER);
        assertFalse(result.solutions().get(0).strictEligible());
        assertTrue(service.save(9, SAVE, OWNER).reused());
        rejected(409, () -> service.read(9, PIN, VIEWER));
        rejected(409, () -> service.save(9, SAVE, OTHER));
        rejected(409, () -> service.review(9, 27, REVIEW, OTHER));
        verify(ledger, never()).decide(any(), any(), any());
        verify(finder, never()).detail(any());
        verifyNoInteractions(index);
    }

    @Test
    void previouslyVerifiedPathIsNotSelectableOnDraft() {
        prepare();
        when(ledger.scope(PIN, false)).thenReturn(new SolutionLedger.Scope("MATH", "DRAFT"));
        when(finder.matchesOwnDraft(PIN.asRequest(), OTHER.name())).thenReturn(true);
        var method = new SolutionContract.Method(1, "3", 1, "进位", "MAIN", "s1");
        var stamp = new SolutionLedger.Stamp("proof", "9", "VERIFIED", "date", null);
        var row = new Entry(27, "b", "carry", 1, STEPS, "实价123元", "first", "VERIFIED",
                ROW.evidence(), stamp, List.of(method));
        when(ledger.latest(PIN, "MATH")).thenReturn(List.of(row));
        var result = service.read(9, PIN, OTHER);
        assertEquals("INCOMPLETE", result.status());
        assertFalse(result.solutions().get(0).strictEligible());
        assertFalse(result.solutions().get(0).canReview());
    }

    @Test
    void noMethodStillReadableWithPermissionHints() {
        prepare();
        var path = service.read(9, PIN, OWNER).solutions().get(0);
        assertFalse(path.canReview());
        assertFalse(path.strictEligible());
        assertTrue(path.gaps().contains("METHOD_UNPROVEN"));
        assertTrue(service.read(9, PIN, OTHER).solutions().get(0).canReview());
        assertFalse(service.read(9, PIN, VIEWER).canEdit());
        rejected(409, () -> service.review(9, 27, REVIEW, OTHER));
        verify(ledger, never()).decide(any(), any(), any());
    }

    @Test
    void enforceIndependentReviewerAndOriginalActorReplay() {
        prepare();
        assertTrue(service.save(9, SAVE, OWNER).reused());
        rejected(409, () -> service.save(9, SAVE, OTHER));
        rejected(403, () -> service.review(9, 27, REVIEW, OWNER));
        rejected(403, () -> service.review(9, 27, REVIEW, new Actor(7, "renamed", false, true, false)));
        rejected(409, () -> service.review(9, 28, REVIEW, OTHER));
        verifyNoInteractions(index);
    }

    @Test
    void staleVersionAndConflictingRetryNeverInsert() {
        prepare();
        rejected(409, () -> service.save(9, new Save(PIN, "carry", 0, STEPS, "113元", "solve-1", List.of(), List.of()), OWNER));
        rejected(409, () -> service.save(9, new Save(PIN, "carry", 3, STEPS, "123元", "solve-1", List.of(), List.of()), OWNER));
        verify(ledger, never()).insert(any(), any());
    }

    @Test
    void rejectWrongPartReferencesAndMissingMethods() {
        rejected(400, () -> service.save(9, new Save(PIN, "carry", 0, STEPS, "123元", "solve-1",
                List.of(new Link("2", 1, "MAIN", "s3")), List.of()), OWNER));
        rejected(400, () -> service.save(9, new Save(PIN, "carry", 0, STEPS, "123元", "/Users/private", List.of(), List.of()), OWNER));
        rejected(400, () -> service.read(9, new Pin("9", "0", "44", PIN.contentHash(), "a", List.of("a")), OWNER));
        rejected(400, () -> service.read(9, new Pin("9", "0", "44", PIN.contentHash(), "", List.of("b")), OWNER));
        rejected(400, () -> service.read(8, PIN, OWNER));
        verifyNoInteractions(finder, ledger);
    }

    @Test
    void accessDeniedHidesObjectsAndCounts() {
        var result = impacts.read(9, PIN, "RENDER", 1, 20, VIEWER, false);
        assertEquals("FORBIDDEN", result.status());
        assertTrue(result.items().isEmpty());
        assertFalse(result.hasMore());
        verifyNoInteractions(queries, questions);
    }

    @Test
    void traceWithdrawnOriginalEvenWhenNoLongerEligible() {
        Pin whole = new Pin("9", "0", "44", PIN.contentHash(), "", List.of());
        var q = new KbQuestion();
        q.setId(9L);
        q.setStatus("DRAFT");
        q.setRowVersion(0L);
        q.setContentRevisionId(44L);
        q.setContentHash(PIN.contentHash());
        when(questions.get(9L)).thenReturn(q);
        when(queries.children(whole, 21, 0)).thenReturn(List.of());
        assertEquals("EMPTY", impacts.read(9, whole, "CHILD", 1, 20, VIEWER, true).status());
        when(queries.products(whole, 21, 0)).thenThrow(new QueryTimeoutException("timeout"));
        assertEquals(List.of("LIMITED"), impacts.read(9, whole, "PRODUCT", 1, 20, VIEWER, true).gaps());
        q.setRowVersion(1L);
        rejected(409, () -> impacts.read(9, whole, "CHILD", 1, 20, VIEWER, true));
    }
}
