package com.ruoyi.knowledge.review;

import com.alibaba.fastjson2.JSON;
import java.util.List;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.SecurityUtils;
import org.springframework.stereotype.Component;

/** The CLI transports the bytes. Only the confirmed, current approval binds them to a question. */
@Component
public class TeachingAuthorizations {
    private final KbReviewService approvals;
    private final KbReviewGate gate;

    public TeachingAuthorizations(KbReviewService approvals, KbReviewGate gate) {
        this.approvals = approvals;
        this.gate = gate;
    }

    public record Operator(long id, String name) {}

    public Operator operator() {
        approvals.requireAutomaticReviewer();
        if (!gate.held() || !SecurityUtils.hasPermi("knowledge:question:query")) {
            throw new ServiceException("未获本次题目维护授权", 403);
        }
        return new Operator(SecurityUtils.getUserId(), SecurityUtils.getUsername());
    }

    public String confirm(Operator operator, long question, String row, String revision, String hash, String digest) {
        if (!gate.held()) { throw new IllegalStateException("Approval evidence requires the quality gate"); }
        var receipt = approvals.approval(question);
        if (!matches(receipt, operator, question, row, revision, hash, digest)) {
            throw new ServiceException("当前批准账册未确认这份解题凭据，请查原版本", 409);
        }
        return receipt.before().rowVersion();
    }

    static boolean matches(ReviewModels.Prepared receipt, Operator operator, long question, String row,
                           String revision, String hash, String digest) {
        return receipt != null && KbAutomaticReviewBatch.ACTION.equals(receipt.action())
                && KbAutomaticReviewBatch.validLedgerEntry(receipt)
                && Long.toString(question).equals(receipt.after().questionId())
                && row.equals(receipt.after().rowVersion())
                && receipt.after().contentHash().equals(receipt.before().contentHash())
                && receipt.after().facts().equals(receipt.before().facts())
                // AutoBatchItem.contentHash uses the full review basis, not Snapshot.contentHash alone.
                && hash.equals(KbReviewLedger.hash(JSON.toJSONBytes(
                        List.of(receipt.after().contentHash(), receipt.after().facts()))))
                && receipt.evidence().stream().anyMatch(e -> "AUTO_REQUESTOR".equals(e.kind())
                && (operator.id() + ":" + operator.name()).equals(e.identity()))
                && receipt.evidence().stream().anyMatch(e -> "AUTO_SOLUTION".equals(e.kind())
                && revision.equals(e.identity()) && digest.equals(e.hash()));
    }
}
