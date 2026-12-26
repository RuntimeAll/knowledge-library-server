package com.ruoyi.knowledge.review;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.review.ReviewModels.AutoBatchCommand;
import com.ruoyi.knowledge.review.ReviewModels.AutoBatchItem;
import com.ruoyi.knowledge.review.ReviewModels.Prepared;
import com.ruoyi.knowledge.review.ReviewModels.Snapshot;
import com.ruoyi.knowledge.review.TeachingAuthorizations.Operator;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class TeachingAuthorizationsTest {
    private static final String HASH = "a".repeat(64);
    private static final String DIGEST = "b".repeat(64);
    private final KbReviewService reviews = mock(KbReviewService.class);
    private final KbReviewGate gate = new KbReviewGate();
    private final TeachingAuthorizations auth = new TeachingAuthorizations(reviews, gate);
    private final Operator user = new Operator(7, "test");

    @Test void requiresAutomaticApprovalAccountAndGate() {
        doThrow(new ServiceException("not permitted", 403)).when(reviews).requireAutomaticReviewer();
        assertEquals(403, assertThrows(ServiceException.class, auth::operator).getCode());
        assertThrows(IllegalStateException.class, () -> auth.confirm(user, 8, "1", "9", HASH, DIGEST));
    }

    @Test void proofMustBeConfirmedForTheCurrentVersionRequesterAndOriginalBytes() {
        var facts = List.of(new ReviewModels.Fact("KP", "3", "1"));
        String basis = KbReviewLedger.hash(com.alibaba.fastjson2.JSON.toJSONBytes(List.of(HASH, facts)));
        var item = new AutoBatchItem(8L, "item", 0L, 9L, basis, HASH, DIGEST);
        var command = new AutoBatchCommand(false, "batch", HASH, List.of(item));
        var proof = new Prepared("op", HASH, KbAutomaticReviewBatch.ACTION, KbAutomaticReviewBatch.SYSTEM_ACTOR,
                "", ReviewPolicies.AUTOMATIC, new Snapshot("8", "0", "DRAFT", HASH, facts),
                new Snapshot("8", "1", "READY", HASH, facts), null, null, List.of(), List.of(),
                KbAutomaticReviewBatch.evidence(command, item, "7:test"));
        when(reviews.approval(8L)).thenReturn(proof);
        gate.enter();
        try {
            assertEquals("0", auth.confirm(user, 8, "1", "9", basis, DIGEST));
            assertThrows(ServiceException.class, () -> auth.confirm(user, 8, "1", "9", HASH, DIGEST));
            var stale = KbReviewLedger.hash(com.alibaba.fastjson2.JSON.toJSONBytes(List.of(HASH, List.of())));
            assertThrows(ServiceException.class, () -> auth.confirm(user, 8, "1", "9", stale, DIGEST));
            assertThrows(ServiceException.class, () -> auth.confirm(user, 8, "2", "9", basis, DIGEST));
            assertThrows(ServiceException.class, () -> auth.confirm(user, 8, "1", "5", basis, DIGEST));
            assertThrows(ServiceException.class, () -> auth.confirm(user, 8, "1", "9", basis, HASH));
            assertThrows(ServiceException.class, () -> auth.confirm(user, 6, "1", "9", basis, DIGEST));
            Operator other = new Operator(5, "test");
            assertThrows(ServiceException.class, () -> auth.confirm(other, 8, "1", "9", basis, DIGEST));
        } finally { gate.leave(); }
    }
}
