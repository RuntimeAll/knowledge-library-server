package com.ruoyi.knowledge.review;

import com.alibaba.fastjson2.JSON;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.review.ReviewModels.AutoBatchCommand;
import com.ruoyi.knowledge.review.ReviewModels.AutoBatchItem;
import com.ruoyi.knowledge.review.ReviewModels.Evidence;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

/** Request identity and durable evidence for the system review action. */
final class KbAutomaticReviewBatch {
    static final String ACTION = "AUTO_APPROVE";
    static final String SYSTEM_ACTOR = "__system_question_auto_review__";
    private static final Set<String> EVIDENCE_TYPES = Set.of("AUTO_REQUESTOR", "AUTO_BATCH", "AUTO_SUBMISSION", "AUTO_SOLUTION");

    private KbAutomaticReviewBatch() { }

    static void validate(AutoBatchCommand command) {
        if (command == null || command.dryRun() == null || !key(command.batchKey(), 128) || !digest(command.batchSha256())
                || command.items() == null || command.items().isEmpty() || command.items().size() > 50
                || command.items().stream().anyMatch(item -> !validItem(item))
                || command.items().stream().map(AutoBatchItem::questionId).distinct().count() != command.items().size()) {
            throw new ServiceException("自动审校须提供批次键、清单摘要和1至50个版本与证据齐全的不同题目", 400);
        }
    }

    private static boolean validItem(AutoBatchItem item) {
        return item != null && item.questionId() != null && item.questionId() > 0 && key(item.clientKey(), 160)
                && item.rowVersion() != null && item.rowVersion() >= 0
                && item.contentRevisionId() != null && item.contentRevisionId() > 0
                && digest(item.contentHash()) && digest(item.submissionSha256()) && digest(item.solutionSha256());
    }

    static String operationId(AutoBatchCommand command, AutoBatchItem item) {
        return "auto-review:" + KbReviewLedger.hash(JSON.toJSONBytes(List.of(command.batchKey(), item.questionId())));
    }

    static String requestHash(AutoBatchCommand command, AutoBatchItem item, String requestor) {
        return KbReviewLedger.hash(JSON.toJSONBytes(List.of(ReviewPolicies.AUTOMATIC,
                requestor, command.batchKey(), command.batchSha256(), item)));
    }

    static List<Evidence> evidence(AutoBatchCommand command, AutoBatchItem item, String requestor) {
        return List.of(new Evidence("AUTO_REQUESTOR", requestor, hash(requestor)),
                new Evidence("AUTO_BATCH", command.batchKey(), command.batchSha256()),
                new Evidence("AUTO_SUBMISSION", item.clientKey(), item.submissionSha256()),
                new Evidence("AUTO_SOLUTION", item.contentRevisionId().toString(), item.solutionSha256()));
    }

    static boolean isAutomaticEvidence(Evidence evidence) {
        return evidence != null && evidence.kind() != null && EVIDENCE_TYPES.contains(evidence.kind());
    }

    static boolean conflictsWithBatch(ReviewModels.Prepared prepared, AutoBatchCommand command) {
        return ACTION.equals(prepared.action()) && prepared.evidence() != null
                && prepared.evidence().stream().anyMatch(value -> "AUTO_BATCH".equals(value.kind())
                        && command.batchKey().equals(value.identity()) && !command.batchSha256().equals(value.hash()));
    }

    static boolean reusesEarlierRevisionEvidence(ReviewModels.Prepared prepared, AutoBatchItem item) {
        if (!ACTION.equals(prepared.action()) || !item.questionId().toString().equals(prepared.after().questionId())
                || prepared.evidence() == null) { return false; }
        boolean sameRevision = prepared.evidence().stream().anyMatch(value -> "AUTO_SOLUTION".equals(value.kind())
                && item.contentRevisionId().toString().equals(value.identity()));
        return !sameRevision && prepared.evidence().stream().anyMatch(value ->
                ("AUTO_SOLUTION".equals(value.kind()) && item.solutionSha256().equals(value.hash()))
                || ("AUTO_SUBMISSION".equals(value.kind()) && item.submissionSha256().equals(value.hash())));
    }

    static boolean validLedgerEntry(ReviewModels.Prepared prepared) {
        var evidence = prepared.evidence() == null ? List.<Evidence>of() : prepared.evidence();
        List<Evidence> automatic = evidence.stream().filter(KbAutomaticReviewBatch::isAutomaticEvidence).toList();
        if (!ACTION.equals(prepared.action())) {
            return automatic.isEmpty() && !ReviewPolicies.AUTOMATIC.equals(prepared.policyVersion());
        }
        return SYSTEM_ACTOR.equals(prepared.actor()) && ReviewPolicies.AUTOMATIC.equals(prepared.policyVersion())
                && "DRAFT".equals(prepared.before().status()) && "READY".equals(prepared.after().status())
                && automatic.size() == EVIDENCE_TYPES.size()
                && automatic.stream().map(Evidence::kind).distinct().count() == EVIDENCE_TYPES.size()
                && automatic.stream().allMatch(KbAutomaticReviewBatch::validEvidence);
    }

    private static boolean validEvidence(Evidence evidence) {
        if (!digest(evidence.hash())
                || !key(evidence.identity(), "AUTO_SUBMISSION".equals(evidence.kind()) ? 160 : 128)) { return false; }
        return switch (evidence.kind()) {
            case "AUTO_REQUESTOR" -> evidence.identity().matches("[1-9][0-9]{0,18}:.+")
                    && hash(evidence.identity()).equals(evidence.hash());
            case "AUTO_SOLUTION" -> evidence.identity().matches("[1-9][0-9]{0,18}");
            default -> true;
        };
    }

    private static boolean key(String value, int limit) { return value != null && !value.isBlank() && value.length() <= limit; }
    private static boolean digest(String value) { return value != null && value.matches("[0-9a-f]{64}"); }
    private static String hash(String value) { return KbReviewLedger.hash(value.getBytes(StandardCharsets.UTF_8)); }
}
