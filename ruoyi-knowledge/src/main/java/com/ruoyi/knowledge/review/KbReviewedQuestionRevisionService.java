package com.ruoyi.knowledge.review;

import com.alibaba.fastjson2.JSON;
import com.ruoyi.knowledge.composition.KbPaperOccurrenceCompletion;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.SecurityUtils;
import com.ruoyi.knowledge.domain.KbQuestion;
import com.ruoyi.knowledge.importing.ReviewedQuestionRevisionWriter;
import com.ruoyi.knowledge.mapper.KbAutomaticReviewMapper;
import com.ruoyi.knowledge.mapper.KbReviewMapper;
import com.ruoyi.knowledge.review.ReviewModels.Check;
import com.ruoyi.knowledge.review.ReviewModels.Prepared;
import com.ruoyi.knowledge.review.ReviewModels.Snapshot;
import com.ruoyi.knowledge.review.ReviewedQuestionRevision.Command;
import com.ruoyi.knowledge.review.ReviewedQuestionRevision.Result;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Serializes review and candidate writes under the standard approval gate and recovery protocol. */
@Service
public class KbReviewedQuestionRevisionService {
    private final KbReviewGate gate;
    private final KbReviewLedger ledger;
    private final KbReviewService reviews;
    private final KbReviewProofs proofs;
    private final KbAutomaticReviewMapper sources;
    private final KbReviewMapper dependencies;
    private final ReviewedQuestionRevisionWriter writer;
    private final KbPaperOccurrenceCompletion occurrences;
    private final TransactionTemplate transaction;

    public KbReviewedQuestionRevisionService(KbReviewGate gate, KbReviewLedger ledger, KbReviewService reviews,
            KbReviewProofs proofs, KbAutomaticReviewMapper sources, KbReviewMapper dependencies,
            ReviewedQuestionRevisionWriter writer, KbPaperOccurrenceCompletion occurrences, PlatformTransactionManager transactions) {
        this.gate = gate;
        this.ledger = ledger;
        this.reviews = reviews;
        this.proofs = proofs;
        this.sources = sources;
        this.dependencies = dependencies;
        this.writer = writer;
        this.occurrences = occurrences;
        this.transaction = new TransactionTemplate(transactions);
    }

    public Result revise(Command command) {
        reviews.requireAutomaticReviewer();
        long userId = SecurityUtils.getUserId();
        String actor = SecurityUtils.getUsername();
        ReviewedQuestionRevision.validate(command, userId, actor);
        // Serialize the patch as its actual JSON, avoiding bean projection of a JSON tree in the ledger fingerprint.
        var patch = (ObjectNode) JsonMapper.shared().valueToTree(command.patch());
        String identity = KbReviewLedger.hash(JSON.toJSONBytes(java.util.Arrays.asList(userId, actor, command.operationId(),
                command.questionId(), command.expectedRowVersion(), command.expectedContentRevisionId(),
                command.expectedContentHash(), patch.toString(), command.candidateContentHash(), command.evidence())));
        gate.enter();
        try {
            if (!command.dryRun()) { reviews.recover(); }
            else if (ledger.operations().stream().anyMatch(op -> ledger.terminal(op.operationId()) == null)) {
                throw new ServiceException("审核操作待对账，请先按原键恢复", 503);
            }
            var previous = ledger.prepared(command.operationId());
            if (previous != null || ledger.exception(command.operationId()) != null) {
                return replay(command, previous, identity);
            }
            Result result;
            try {
                result = transaction.execute(tx -> stageAndReview(command, actor, identity, patch, tx));
            } catch (RuntimeException failure) {
                if (!command.dryRun() && ledger.prepared(command.operationId()) != null) {
                    reviews.recover();
                    if ("CONFIRMED".equals(ledger.terminal(command.operationId()).outcome())) {
                        return replay(command, ledger.prepared(command.operationId()), identity);
                    }
                }
                throw failure;
            }
            if ("APPROVED".equals(result.status())) { ledger.finish(command.operationId(), "CONFIRMED"); }
            return result;
        } finally {
            gate.leave();
        }
    }

    private Result stageAndReview(Command command, String actor, String identity, ObjectNode patch, TransactionStatus tx) {
        KbQuestion old = reviews.current(command.questionId(), true);
        Long oldRevision = writer.revisionId(old.getId());
        String oldBasis = proofs.basis(old);
        if (!Objects.equals(command.expectedRowVersion(), old.getRowVersion()) || !command.expectedContentHash().equals(oldBasis)) {
            return blocked(command, old, oldRevision, oldBasis, "VERSION_MISMATCH", "行版本、共享修订或依赖摘要发生变化");
        }
        Snapshot before = reviews.snapshot(old);
        var previousApproval = reviews.approval(old.getId());
        boolean currentApproval = previousApproval != null && before.equals(previousApproval.after())
                && reviews.currentApproval(old, previousApproval);
        if (currentApproval && command.patch().isEmpty() && command.expectedContentRevisionId() == null) {
            return bootstrap(command, old, oldRevision, oldBasis, actor);
        }
        if (!Objects.equals(command.expectedContentRevisionId(), oldRevision)) {
            return blocked(command, old, oldRevision, oldBasis, "VERSION_MISMATCH", "行版本、共享修订或依赖摘要发生变化");
        }
        if (!List.of("READY", "DRAFT").contains(old.getStatus()) || reviews.explicitlyGoverned(old.getId())) {
            return blocked(command, old, oldRevision, oldBasis, "LIFECYCLE_BLOCKED", "题目存有显式治理记录或处于停用状态");
        }
        if (!"EXTRACTED".equals(old.getCreationKind())) {
            return blocked(command, old, oldRevision, oldBasis, "ORIGIN", "此流程仅适用于已登记原件出处的公共转录题");
        }
        var requestedOrigins = patch.remove("origins");
        if (requestedOrigins != null && (!requestedOrigins.isArray() || requestedOrigins.isEmpty())) {
            return blocked(command, old, oldRevision, oldBasis, "PATCH_INVALID", "origins 须为非空题源数组");
        }
        if (currentApproval && oldRevision != null && requestedOrigins == null && patch.isEmpty()) {
            return result(command, old, oldRevision, oldBasis, null, List.of(), "ALREADY_READY", null, null);
        }
        final ReviewedQuestionRevisionWriter.Candidate candidate;
        try { candidate = writer.candidate(old, patch); }
        catch (ServiceException rejection) {
            return blocked(command, old, oldRevision, oldBasis, "PATCH_INVALID", rejection.getMessage());
        }
        boolean preservesChildren = currentApproval && proofs.preservesCurrentChildren(old.getId(), previousApproval);
        String originDigest = null;
        if (requestedOrigins != null) {
            originDigest = occurrences.apply(old.getId(), JSON.parseArray(requestedOrigins.toString()), actor);
        }
        var origin = sources.sourceEvidence(old.getId());
        if (origin.isEmpty() || origin.stream().anyMatch(KbAutomaticReviewMapper.SourceEvidence::rejected)
                || !sources.hasLocatedOriginal(old.getId(), requestedOrigins == null)) {
            tx.setRollbackOnly();
            return blocked(command, old, oldRevision, oldBasis, "SOURCE_EVIDENCE",
                    "须留有原件出处及原题位置，且原件来源没有被显式拒绝");
        }
        writer.stage(old, candidate, actor);
        KbQuestion staged = reviews.current(old.getId(), true);
        Snapshot after = reviews.snapshot(staged);
        String newBasis = proofs.basis(staged);
        boolean sameTeachingAndDependencies = ReviewedQuestionRevision.sameFrozenDependencies(before, after)
                && ReviewedQuestionRevision.teachingContentMatches(old, staged);
        String compatiblePriorApproval = currentApproval && sameTeachingAndDependencies
                ? previousApproval.operationId() : null;
        if ((!sameTeachingAndDependencies || !oldBasis.equals(newBasis) && !preservesChildren)
                && dependencies.impact(old.getId()).childCount() > 0) {
            tx.setRollbackOnly();
            return blocked(command, old, oldRevision, oldBasis, "DEPENDENT_QUESTIONS",
                    "修订会改变已有派生题的冻结母题内容、来源或资格依赖");
        }
        // Preview inserts roll back, but still consume auto-increment occurrence ids.
        Object dependencyIdentity = originDigest == null ? newBasis : List.of(originDigest,
                after.facts().stream().filter(fact -> !"OCCURRENCE".equals(fact.kind())).toList());
        String candidateHash = KbReviewLedger.hash(JSON.toJSONBytes(List.of(old.getId(), staged.getRowVersion(),
                oldBasis, dependencyIdentity, writer.sharedHash(candidate))));
        var exception = currentApproval && oldBasis.equals(newBasis) && previousApproval.granularityExceptionId() != null
                ? ledger.exception(previousApproval.granularityExceptionId()) : null;
        if (exception == null && oldBasis.equals(newBasis)) { exception = proofs.matching(old); }
        List<Check> checks = new ArrayList<>(reviews.revisionChecks(staged, exception != null));
        checks.add(new Check("DIFFICULTY", "须有已核对的难度", staged.getDifficulty() != null));
        checks.add(new Check("EXPLICIT_CHAPTER", "显式章节点须挂同学科、已确认教材及题目实际考点",
                writer.chaptersMatch(staged.getId())));
        var firstFailure = checks.stream().filter(check -> !check.passed()).findFirst().orElse(null);
        if (command.dryRun() || firstFailure != null || !Objects.equals(command.candidateContentHash(), candidateHash)) {
            tx.setRollbackOnly();
            return result(command, old, oldRevision, oldBasis, candidateHash, checks,
                    firstFailure != null ? "BLOCKED" : command.dryRun() ? "READY_TO_APPROVE" : "BLOCKED",
                    firstFailure != null ? firstFailure.code() : command.dryRun() ? null : "CANDIDATE_MISMATCH",
                    firstFailure != null ? firstFailure.message() : command.dryRun() ? null : "独立复核后候选内容或依赖已变化");
        }
        if (reusesEarlierEvidence(command, candidateHash)) {
            tx.setRollbackOnly();
            return blocked(command, old, oldRevision, oldBasis, "STALE_EVIDENCE", "较早题目版本的解题或独立复核摘要不可重用");
        }
        long revision = writer.saveShared(staged, candidate, actor);
        var evidence = proofs.evidence(staged, exception);
        String auditCategory = ledger.saveRevisionEvidence(new ReviewedQuestionRevision.ArchivedEvidence(
                command.operationId(), identity, revision, candidateHash, command.evidence()));
        ledger.prepare(new Prepared(command.operationId(), identity, "APPROVE", actor,
                ReviewedQuestionRevision.reason(compatiblePriorApproval), ReviewPolicies.STANDARD, before, after,
                exception == null ? null : exception.exceptionId(), auditCategory, List.of(), List.of(), evidence));
        return result(command, staged, revision, newBasis, candidateHash, checks, "APPROVED", null, null);
    }

    private Result bootstrap(Command command, KbQuestion old, Long revision, String basis, String actor) {
        var hash = KbReviewLedger.hash(JSON.toJSONBytes(List.of(old.getId(), old.getRowVersion(), basis, writer.bootstrapHash(old))));
        if (command.dryRun()) {
            return result(command, old, revision, basis, hash, List.of(), "READY_TO_APPROVE", null, null);
        }
        if (!hash.equals(command.candidateContentHash())) {
            return blocked(command, old, revision, basis, "CANDIDATE_MISMATCH", "原批准版本或 V2 内容已变化");
        }
        if (revision != null) {
            if (!writer.currentSharedMatches(old)) {
                return blocked(command, old, revision, basis, "VERSION_MISMATCH", "现行共享修订与批准题面不一致");
            }
            return result(command, old, revision, basis, hash, List.of(), "SHARED_HEAD_EXISTS", null, null);
        }
        long newRevision = writer.bootstrapShared(old, actor);
        return result(command, old, newRevision, basis, hash, List.of(), "SHARED_HEAD_IMPORTED", null, null);
    }

    private boolean reusesEarlierEvidence(Command command, String candidateHash) {
        return ledger.operations().stream().filter(ReviewedQuestionRevision::isRevisionApproval)
                .filter(operation -> command.questionId().toString().equals(operation.after().questionId())
                        && "CONFIRMED".equals(ledger.terminal(operation.operationId()).outcome()))
                .map(ledger::revisionEvidence)
                .anyMatch(value -> !candidateHash.equals(value.candidateContentHash())
                        && (command.evidence().solutionSha256().equals(value.evidence().solutionSha256())
                            || command.evidence().reviewSha256().equals(value.evidence().reviewSha256())));
    }

    private Result replay(Command command, Prepared previous, String identity) {
        if (command.dryRun() || !ReviewedQuestionRevision.isRevisionApproval(previous)
                || !previous.requestHash().equals(identity)) {
            throw new ServiceException("operationId 已用于其他请求", 409);
        }
        var current = reviews.current(command.questionId(), false);
        var recorded = ledger.revisionEvidence(previous);
        var revision = writer.revisionId(current.getId());
        String basis = proofs.basis(current);
        if ("CONFIRMED".equals(ledger.terminal(command.operationId()).outcome())
                && Objects.equals(revision, recorded.contentRevisionId())
                && reviews.snapshot(current).equals(previous.after()) && reviews.currentApproval(current, previous)) {
            return result(command, current, revision, basis, recorded.candidateContentHash(), List.of(), "ALREADY_APPROVED", null, null);
        }
        return blocked(command, current, revision, basis, "APPROVAL_NO_LONGER_CURRENT", "原审批已回滚或已被后续版本替换");
    }

    private static Result blocked(Command command, KbQuestion old, Long revision, String basis, String code, String message) {
        return result(command, old, revision, basis, null, List.of(new Check(code, message, false)), "BLOCKED", code, message);
    }

    private static Result result(Command command, KbQuestion question, Long revision, String basis, String candidate,
            List<Check> checks, String status, String reason, String message) {
        return new Result(question.getId().toString(), status, reason, message, command.operationId(),
                question.getRowVersion().toString(), revision == null ? null : revision.toString(), basis, candidate, List.copyOf(checks));
    }
}
