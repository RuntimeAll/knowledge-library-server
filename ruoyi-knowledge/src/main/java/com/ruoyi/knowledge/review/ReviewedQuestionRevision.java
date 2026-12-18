package com.ruoyi.knowledge.review;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.ruoyi.common.exception.ServiceException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Version-bound command for correcting an existing public question and qualifying it in one commit. */
public final class ReviewedQuestionRevision {
    static final String CATEGORY_PREFIX = "REVIEWED_REVISION:";

    private ReviewedQuestionRevision() { }

    public record Command(String operationId,
            @JsonFormat(shape = JsonFormat.Shape.STRING) Long questionId,
            @JsonFormat(shape = JsonFormat.Shape.STRING) Long expectedRowVersion,
            @JsonFormat(shape = JsonFormat.Shape.STRING) Long expectedContentRevisionId,
            String expectedContentHash, Boolean dryRun, Map<String, Object> patch,
            String candidateContentHash, Evidence evidence) { }

    public record Evidence(String reviewerId, String sourceSha256, String solutionSha256, String reviewSha256) { }

    public record Result(String questionId, String status, String reasonCode, String message, String operationId,
            String rowVersion, String contentRevisionId, String contentHash, String candidateContentHash,
            List<ReviewModels.Check> checks) { }

    static void validate(Command command, long userId, String actor) {
        if (command == null || !key(command.operationId()) || command.questionId() == null || command.questionId() < 1
                || command.expectedRowVersion() == null || command.expectedRowVersion() < 0
                || command.expectedRowVersion() == Long.MAX_VALUE
                || command.expectedContentRevisionId() != null && command.expectedContentRevisionId() < 1
                || !digest(command.expectedContentHash()) || command.dryRun() == null || command.patch() == null) {
            throw new ServiceException("须提供原操作键、题目和同版行版本、完整摘要及候选修订", 400);
        }
        if (!command.dryRun()) {
            Evidence proof = command.evidence();
            if (!digest(command.candidateContentHash()) || proof == null || !key(proof.reviewerId())
                    || proof.reviewerId().equalsIgnoreCase(actor) || proof.reviewerId().equals(Long.toString(userId))
                    || !digest(proof.sourceSha256()) || !digest(proof.solutionSha256()) || !digest(proof.reviewSha256())
                    || Set.copyOf(Arrays.asList(proof.sourceSha256(), proof.solutionSha256(), proof.reviewSha256())).size() != 3) {
                throw new ServiceException("提交须提供候选同版摘要及分别核对的原件、正式解题与独立复核证据", 400);
            }
        }
    }

    /** A companion to the standard journal entry, which remains readable by earlier server versions. */
    public record ArchivedEvidence(String operationId, String requestHash, long contentRevisionId,
            String candidateContentHash, Evidence evidence) { }

    static boolean isRevisionApproval(ReviewModels.Prepared prepared) {
        return prepared != null && "APPROVE".equals(prepared.action()) && prepared.reasonCategory() != null
                && prepared.reasonCategory().startsWith(CATEGORY_PREFIX);
    }

    static boolean validArchive(ReviewModels.Prepared prepared, ArchivedEvidence value, String id) {
        return value != null && digest(id) && KbReviewLedger.hash(com.alibaba.fastjson2.JSON.toJSONBytes(value)).equals(id)
                && prepared.operationId().equals(value.operationId()) && prepared.requestHash().equals(value.requestHash())
                && ReviewPolicies.STANDARD.equals(prepared.policyVersion())
                && Set.of("DRAFT", "READY").contains(prepared.before().status()) && "READY".equals(prepared.after().status())
                && value.contentRevisionId() > 0 && digest(value.candidateContentHash()) && value.evidence() != null
                && key(value.evidence().reviewerId()) && digest(value.evidence().sourceSha256())
                && digest(value.evidence().solutionSha256()) && digest(value.evidence().reviewSha256());
    }

    private static boolean digest(String value) { return value != null && value.matches("[a-f0-9]{64}"); }
    private static boolean key(String value) { return value != null && !value.isBlank() && value.equals(value.strip())
            && value.length() <= 128 && value.codePoints().noneMatch(Character::isISOControl); }
}
