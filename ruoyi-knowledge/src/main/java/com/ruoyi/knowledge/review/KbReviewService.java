package com.ruoyi.knowledge.review;

import com.ruoyi.knowledge.mapper.KbReviewMapper;

import com.alibaba.fastjson2.JSON;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.SecurityUtils;
import com.ruoyi.knowledge.domain.KbQuestion;
import com.ruoyi.knowledge.html.KbHtmlLayout;
import com.ruoyi.knowledge.mapper.KbQuestionMapper;
import com.ruoyi.knowledge.review.ReviewModels.AutoBatchCommand;
import com.ruoyi.knowledge.review.ReviewModels.AutoBatchItem;
import com.ruoyi.knowledge.review.ReviewModels.AutoBatchResult;
import com.ruoyi.knowledge.review.ReviewModels.AutoItemResult;
import com.ruoyi.knowledge.service.impl.KnowledgeDictionary;
import com.ruoyi.knowledge.service.impl.QuestionContentRules;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Review use cases and recovery own their outermost transaction, independent of ordinary edits. */
@Service
public class KbReviewService {
    public static final String POLICY = ReviewPolicies.STANDARD;
    private static final long DEFAULT_AUTOMATIC_REVIEW_USER_ID = 132L;
    private final KbReviewLedger ledger;
    private final KbReviewGate gate;
    private final KbQuestionMapper questions;
    private final KbReviewMapper mapper;
    private final KnowledgeDictionary dictionary;
    private final TransactionTemplate transaction;
    private final boolean enabled;
    @Value("${knowledge.review.misiai-publication-enabled:false}")
    private boolean misiaiPublicationEnabled;
    @Value("${knowledge.review.auto-approval-enabled:true}")
    private boolean automaticApprovalEnabled = true;
    private long automaticReviewUserId = DEFAULT_AUTOMATIC_REVIEW_USER_ID;
    private KbAutomaticReviewQualification automaticQualification;
    private final KbReviewProofs proofs;
    private ApprovalProjection projection;

    private record ApprovalProjection(long generation, String json, Map<String, ReviewModels.Approval> byQuestionId) {}

    public KbReviewService(KbReviewLedger ledger, KbReviewGate gate, KbQuestionMapper questions,
            KbReviewMapper mapper, KnowledgeDictionary dictionary, KbReviewProofs proofs, PlatformTransactionManager manager,
            @Value("${knowledge.review.enabled:false}") boolean enabled) {
        this.ledger = ledger;
        this.gate = gate;
        this.questions = questions;
        this.mapper = mapper;
        this.dictionary = dictionary;
        this.proofs = proofs;
        transaction = new TransactionTemplate(manager);
        this.enabled = enabled;
    }

    public boolean enabled() { return enabled; }
    public boolean misiaiPublicationEnabled() { return enabled && misiaiPublicationEnabled; }
    public String contentHash(KbQuestion question) { return proofs.basis(question); }

    @Autowired(required = false)
    void setAutomaticReviewQualification(KbAutomaticReviewQualification qualification) {
        this.automaticQualification = qualification;
    }

    @Value("${knowledge.review.auto-approval-user-id:" + DEFAULT_AUTOMATIC_REVIEW_USER_ID + "}")
    void setAutomaticReviewUserId(long userId) {
        if (userId < 1) { throw new IllegalArgumentException("自动审校账号ID必须为正整数"); }
        this.automaticReviewUserId = userId;
    }

    public static boolean isApprovalAction(String action) {
        return "APPROVE".equals(action) || KbAutomaticReviewBatch.ACTION.equals(action);
    }

    public ReviewModels.Readiness readiness(Long id) {
        return readiness(id, ReviewPolicies.STANDARD);
    }

    public ReviewModels.Readiness publicationReadiness(Long id) {
        return readiness(id, ReviewPolicies.PUBLICATION);
    }

    private ReviewModels.Readiness readiness(Long id, String policy) {
        requireEnabled();
        gate.enter();
        try {
            assertResolved();
            KbQuestion question = current(id, false);
            return readiness(question, policy, approval(id), proofs::evidenceValid,
                    candidate -> mapper.usableIds(List.of(candidate), approvalJson(List.of(candidate))).contains(candidate));
        } finally { gate.leave(); }
    }

    private ReviewModels.Readiness readiness(KbQuestion question, String policy, ReviewModels.Prepared approved,
            Predicate<ReviewModels.Prepared> evidenceValid, Predicate<Long> usable) {
        Long id = question.getId();
        String evaluationPolicy = "READY".equals(question.getStatus()) && approved != null
                ? approved.policyVersion() : policy;
        List<ReviewModels.Check> checks = checks(question, evaluationPolicy);
        boolean eligible = approved != null && "READY".equals(question.getStatus())
                && snapshot(question).equals(approved.after()) && evidenceValid.test(approved)
                && usable.test(id);
        return new ReviewModels.Readiness(id.toString(), question.getRowVersion().toString(),
                question.getStatus(), eligible, "DRAFT".equals(question.getStatus())
                && checks.stream().allMatch(ReviewModels.Check::passed), evaluationPolicy, checks,
                mapper.impact(id), approved == null ? null : receipt(approved, "CONFIRMED"), proofs.basis(question),
                approved == null ? null : KbReviewLedger.hash(JSON.toJSONBytes(
                        List.of(approved.after().contentHash(), approved.after().facts()))));
    }

    /** Bounded finder read only. The caller holds the quality gate and a consistent database view.
     * Reuse the current approval check, never the draft checks, impact report or occurrence details. */
    public Map<Long,KbQuestion> finderQuestions(List<Long> ids) {
        if (ids.isEmpty()) { return Map.of(); }
        if (ids.size()>32) { throw new IllegalArgumentException("finder window"); }
        var observation = observePublicationReadiness(Set.copyOf(ids), false);
        var rows = FindApprovalInputs.load(questions, ids);
        var facts = FindApprovalInputs.facts(mapper, ids);
        Map<Long,KbQuestion> result = new HashMap<>();
        Map<String,Boolean> subjects = new HashMap<>();
        Map<String,Boolean> types = new HashMap<>();
        for (Long id : ids) {
            var q = rows.get(id);
            var approval = observation.selected.get(id);
            if (q == null || !id.equals(q.getId()) || q.getRowVersion() == null || !"READY".equals(q.getStatus())
                    || approval == null || !facts.containsKey(id) || facts.get(id).isEmpty()) { continue; }
            var current = new ReviewModels.Snapshot(id.toString(), q.getRowVersion().toString(),
                    q.getStatus(), KbQuestionFingerprint.content(q), facts.get(id));
            if (!current.equals(approval.after()) || !observation.evidenceValid(approval)
                    || !observation.usable(id)) { continue; }
            // Dictionary retirement does not change the question fingerprint. Recheck each classification once.
            if (!subjects.computeIfAbsent(q.getSubject(), key -> enabledCategory("kb_subject", key, "学科"))
                    || !types.computeIfAbsent(q.getQuestionType(), key -> enabledCategory("kb_question_type", key, "题型"))) {
                continue;
            }
            KbHtmlLayout.validateParts(q.getStemHtml(), q.getAnswerHtml(), q.getAnalysisHtml());
            // get(id) normalizes legacy layout before computing the hash. Enforce the same second comparison.
            com.ruoyi.knowledge.service.impl.KbQuestionServiceImpl.normalizeLegacyContentKind(q);
            if (!current.contentHash().equals(KbQuestionFingerprint.content(q))) { continue; }
            q.setContentHash(KbReviewLedger.hash(JSON.toJSONBytes(List.of(current.contentHash(), current.facts()))));
            result.put(id, q);
        }
        observation.verifyCurrent();
        return result;
    }

    private boolean enabledCategory(String type, String value, String label) {
        try {
            dictionary.validate(type, value, label);
            return true;
        } catch (ServiceException disabled) {
            if (!Integer.valueOf(400).equals(disabled.getCode())) { throw disabled; }
            return false;
        }
    }

    /** Snapshot for one read-only publication check while its caller owns the quality gate. */
    PublicationReadinessObservation observePublicationReadiness(Set<Long> ids, boolean recovering) {
        requireEnabled();
        if (!gate.held()) { throw new IllegalStateException("Publication observation requires outer gate"); }
        long generation = recovering ? recoverGeneration() : ledger.generation();
        List<ReviewModels.Prepared> operations = ledger.operations();
        var confirmed = new ArrayList<ReviewModels.Prepared>();
        var selected = new HashMap<Long, ReviewModels.Prepared>();
        for (ReviewModels.Prepared prepared : operations) {
            ReviewModels.Terminal terminal = ledger.terminal(prepared.operationId());
            if (terminal == null) { throw unresolvedApproval(); }
            if (!isApprovalAction(prepared.action()) || !ReviewPolicies.supported(prepared.policyVersion())
                    || !"CONFIRMED".equals(terminal.outcome())) { continue; }
            confirmed.add(prepared);
            Long id = Long.valueOf(prepared.after().questionId());
            if (ids.contains(id)) { selected.merge(id, prepared, KbReviewService::newerApproval); }
        }
        return new PublicationReadinessObservation(generation, operations, confirmed, selected);
    }

    private static ReviewModels.Prepared newerApproval(ReviewModels.Prepared first, ReviewModels.Prepared second) {
        return Long.parseLong(first.after().rowVersion()) >= Long.parseLong(second.after().rowVersion()) ? first : second;
    }

    final class PublicationReadinessObservation {
        private final long generation;
        private final List<ReviewModels.Prepared> operations;
        private final List<ReviewModels.Prepared> confirmed;
        private final Map<Long, ReviewModels.Prepared> selected;
        private Predicate<ReviewModels.Prepared> evidenceValid;
        private Set<Long> usable;

        private PublicationReadinessObservation(long generation, List<ReviewModels.Prepared> operations,
                List<ReviewModels.Prepared> confirmed, Map<Long, ReviewModels.Prepared> selected) {
            this.generation = generation;
            this.operations = operations;
            this.confirmed = confirmed;
            this.selected = selected;
        }

        ReviewModels.Readiness readiness(Long id) {
            KbQuestion question = current(id, false);
            return KbReviewService.this.readiness(question, ReviewPolicies.PUBLICATION, selected.get(id),
                    this::evidenceValid, this::usable);
        }

        void verifyCurrent() {
            if (generation != ledger.generation()) {
                throw new ServiceException("审核账册在发布核对期间变化，请重新自检", 503);
            }
        }

        private boolean evidenceValid(ReviewModels.Prepared approval) {
            if (evidenceValid == null) { evidenceValid = proofs.projectionEvidenceValidator(operations); }
            return evidenceValid.test(approval);
        }

        private boolean usable(Long id) {
            if (usable == null) {
                List<Long> ids = selected.keySet().stream().sorted().toList();
                Map<String, ReviewModels.Approval> approvals = projection != null && generation == projection.generation()
                        ? projection.byQuestionId() : approvalProjection(confirmed, this::evidenceValid);
                Set<Long> matched = new HashSet<>();
                for (int start = 0; start < ids.size(); start += 500) {
                    List<Long> batch = ids.subList(start, Math.min(start + 500, ids.size()));
                    matched.addAll(mapper.usableIds(batch, encodeApprovals(batch, approvals)));
                }
                usable = matched;
            }
            return usable.contains(id);
        }
    }

    public ReviewModels.Receipt act(Long id, String action, ReviewModels.Command command) {
        return act(id, action, command, ReviewPolicies.STANDARD, null, null);
    }

    ReviewModels.Receipt approvePublication(Long id, ReviewModels.Command command,
            ReviewModels.PublicationContext context, String saleOperationKey) {
        return act(id, "APPROVE", command, ReviewPolicies.PUBLICATION, context, saleOperationKey);
    }

    private ReviewModels.Receipt act(Long id, String action, ReviewModels.Command command, String policy,
            ReviewModels.PublicationContext context, String saleOperationKey) {
        requireEnabled();
        validateCommand(command);
        if (!List.of("APPROVE", "RETURN_TO_DRAFT", "SOFT_DELETE", "RESTORE").contains(action))
            { throw new ServiceException("审核动作无效", 400); }
        String actor = SecurityUtils.getUsername();
        String requestHash = KbReviewLedger.hash(JSON.toJSONBytes(context == null
                ? List.of(id, action, actor, command)
                : List.of(id, action, actor, command, policy, context, saleOperationKey)));
        gate.enter();
        try {
            requireOutsideTransaction();
            if (ledger.exception(command.operationId()) != null) { throw new ServiceException("Operation identity already used",409); }
            ReviewModels.Prepared previous = ledger.prepared(command.operationId());
            if (previous != null) {
                if (!requestHash.equals(previous.requestHash())) { throw new ServiceException("operationId已用于其他请求", 409); }
                ReviewModels.Terminal terminal = ledger.terminal(command.operationId());
                if (terminal == null) { recover(); terminal = ledger.terminal(command.operationId()); }
                if (terminal == null) { throw pending(command.operationId()); }
                if ("ABORTED".equals(terminal.outcome())) { throw new ServiceException("该操作已回滚；查看当前版本后使用新operationId", 409); }
                return receipt(previous, terminal.outcome());
            }
            recover();
            ReviewModels.Prepared prepared;
            try {
                prepared = transaction.execute(status -> perform(id, action, command, actor, requestHash, policy));
            } catch (RuntimeException failure) {
                if (ledger.prepared(command.operationId()) != null) {
                    // Commit outcome may be unknown: a NEW locking transaction, never the failed snapshot.
                    recover();
                    ReviewModels.Terminal terminal = ledger.terminal(command.operationId());
                    if (terminal != null && "CONFIRMED".equals(terminal.outcome()))
                        { return receipt(ledger.prepared(command.operationId()), terminal.outcome()); }
                }
                throw failure;
            }
            ledger.finish(command.operationId(), "CONFIRMED");
            return receipt(prepared, "CONFIRMED");
        } finally { gate.leave(); }
    }

    private ReviewModels.Prepared perform(Long id, String action, ReviewModels.Command command,
            String actor, String requestHash, String policy) {
        boolean lifecycle = List.of("RETURN_TO_DRAFT", "SOFT_DELETE").contains(action);
        if (lifecycle && !List.of("STOP_USE", "CONTENT_ERROR", "SOURCE_ERROR").contains(String.valueOf(command.reasonCategory())))
            { throw new ServiceException("退回或删除须明确STOP_USE、CONTENT_ERROR或SOURCE_ERROR", 400); }
        List<Long> affectedIds = lifecycle && !"STOP_USE".equals(command.reasonCategory())
                ? mapper.impacted("QUESTION", id, 1001) : List.of(id);
        if (affectedIds.size() > 1000) { throw new ServiceException("影响超过1000题，须提交精确治理计划", 409); }
        List<KbQuestion> locked = affectedIds.stream().sorted().map(value -> current(value, true)).toList();
        KbQuestion question = locked.stream().filter(q -> id.equals(q.getId())).findFirst().orElseThrow(() -> new ServiceException("题目不存在", 404));
        if (!Objects.equals(question.getRowVersion(), command.expectedRowVersion()))
            { throw new ServiceException("题目版本已变化，请重新查看后审核", 409); }
        String next = switch (action) {
            case "APPROVE" -> {
                if (!"DRAFT".equals(question.getStatus())) { throw new ServiceException("只有草稿可批准", 409); }
                if (!Boolean.TRUE.equals(command.contentReviewed())) { throw new ServiceException("须确认已审查当前完整题面和解答", 400); }
                if (command.expectedContentHash() == null || !command.expectedContentHash().matches("[a-f0-9]{64}"))
                    { throw new ServiceException("批准须携带已审查版本的完整contentHash，请重新读取题目", 400); }
                if (!Objects.equals(command.expectedContentHash(), proofs.basis(question)))
                    { throw new ServiceException("题目内容或依赖已变化，请重新读取并审查", 409); }
                List<String> failures = checks(question, policy).stream().filter(check -> !check.passed())
                        .map(ReviewModels.Check::message).toList();
                if (!failures.isEmpty()) { throw new ServiceException(String.join("；", failures), 409); }
                yield "READY";
            }
            case "SOFT_DELETE" -> {
                if (!List.of("DRAFT", "READY").contains(question.getStatus())) { throw new ServiceException("当前状态不能删除", 409); }
                yield "DELETED";
            }
            case "RESTORE" -> {
                if (!List.of("DELETED", "RETIRED").contains(question.getStatus())) { throw new ServiceException("只有删除或停用题可恢复", 409); }
                yield "DRAFT";
            }
            default -> {
                if (!"READY".equals(question.getStatus())) { throw new ServiceException("只有正常题可退回草稿", 409); }
                yield "DRAFT";
            }
        };
        ReviewModels.Snapshot before = snapshot(question);
        ReviewModels.Snapshot after = new ReviewModels.Snapshot(id.toString(),
                Long.toString(question.getRowVersion() + 1), next, before.contentHash(), before.facts());
        // Error evidence includes stopped and draft intermediates, even when their state does not change.
        List<ReviewModels.Snapshot> affectedBefore = locked.stream().filter(q -> !id.equals(q.getId())).map(this::snapshot).toList();
        List<ReviewModels.Snapshot> affectedAfter = affectedBefore.stream().map(q -> "READY".equals(q.status())
                ? new ReviewModels.Snapshot(q.questionId(), Long.toString(Long.parseLong(q.rowVersion()) + 1),
                        "DRAFT", q.contentHash(), q.facts()) : q).toList();
        ReviewModels.GranularityException exception = "APPROVE".equals(action) ? proofs.matching(question) : null;
        ReviewModels.Prepared prepared = new ReviewModels.Prepared(command.operationId(), requestHash,
                action, actor, command.reason(), policy, before, after,
                exception == null ? null : exception.exceptionId(), command.reasonCategory(), affectedBefore, affectedAfter,
                "APPROVE".equals(action) ? proofs.evidence(question, exception) : List.of());
        ledger.prepare(prepared);
        if (mapper.changeState(id, question.getRowVersion(), next, actor) != 1)
            { throw new ServiceException("题目版本冲突", 409); }
        for (ReviewModels.Snapshot child : affectedBefore)
            { if ("READY".equals(child.status()) && mapper.changeState(Long.valueOf(child.questionId()), Long.valueOf(child.rowVersion()), "DRAFT", actor) != 1)
                { throw new ServiceException("派生题版本冲突，整个操作已回滚", 409); } }
        return prepared;
    }

    public ReviewModels.BatchResult approveBatch(ReviewModels.BatchCommand command) {
        if (command == null || command.items() == null || command.items().isEmpty() || command.items().size() > 50
                || command.items().stream().anyMatch(item -> item == null || item.questionId() == null)
                || command.items().stream().map(ReviewModels.BatchItem::questionId).distinct().count() != command.items().size())
            { throw new ServiceException("批审需1至50个不重复题目", 400); }
        List<ReviewModels.ItemResult> results = new ArrayList<>();
        for (ReviewModels.BatchItem item : command.items()) {
            try {
                ReviewModels.Receipt receipt = act(item.questionId(), "APPROVE", new ReviewModels.Command(
                        item.operationId(), item.expectedRowVersion(), item.reason(), item.contentReviewed(), null, item.expectedContentHash()));
                results.add(new ReviewModels.ItemResult(item.questionId().toString(), item.operationId(),
                        "SUCCESS", receipt, null, null, false, null));
            } catch (ServiceException failure) {
                int code = failure.getCode() == null ? 500 : failure.getCode();
                results.add(new ReviewModels.ItemResult(item.questionId().toString(), item.operationId(),
                        code == 503 ? "PENDING" : code == 409 ? "CONFLICT" : "FAILED", null,
                        Integer.toString(code), failure.getMessage(), code == 503,
                        code == 503 ? "RETRY_SAME_OPERATION" : "REVIEW_CURRENT_VERSION"));
            }
        }
        return new ReviewModels.BatchResult(List.copyOf(results));
    }

    public AutoBatchResult autoApproveBatch(AutoBatchCommand command) {
        Long userId = SecurityUtils.getUserId();
        if (!Long.valueOf(automaticReviewUserId).equals(userId) || !SecurityUtils.hasPermi("knowledge:question:approve")) {
            throw new ServiceException("系统自动审校只开放给有题目批准权限的资料账号", 403);
        }
        requireEnabled();
        if (!automaticApprovalEnabled || automaticQualification == null) {
            throw new ServiceException("系统自动审校暂不可用", 503);
        }
        requireOutsideTransaction();
        KbAutomaticReviewBatch.validate(command);
        String actor = SecurityUtils.getUsername();
        String requestor = userId + ":" + actor;
        var results = new ArrayList<AutoItemResult>();
        for (AutoBatchItem item : command.items()) {
            String operationId = KbAutomaticReviewBatch.operationId(command, item);
            try {
                VerifiedRevision verified = verifyAutomaticRevision(item, actor, operationId, command.dryRun());
                results.add(reviewAutoItem(command, item, actor, requestor, operationId, verified));
            } catch (ServiceException failure) {
                boolean retryable = Integer.valueOf(503).equals(failure.getCode());
                String reason = retryable ? "REVIEW_UNAVAILABLE" : Integer.valueOf(404).equals(failure.getCode())
                        ? "QUESTION_NOT_FOUND" : "REVIEW_BLOCKED";
                results.add(autoResult(item, operationId, retryable ? "RETRY" : "BLOCKED", reason,
                        failure.getMessage(), null, null, null, List.of()));
            } catch (TransientDataAccessException | TransactionException failure) {
                results.add(autoResult(item, operationId, "RETRY", "REVIEW_PENDING",
                        "审校结果待核，请使用原请求重试", null, null, null, List.of()));
            }
        }
        return new AutoBatchResult(List.copyOf(results));
    }

    private AutoItemResult reviewAutoItem(AutoBatchCommand command, AutoBatchItem item, String actor,
            String requestor, String operationId, VerifiedRevision verified) {
        gate.enter();
        try {
            if (command.dryRun()) {
                assertResolved();
                return evaluateAuto(command, item, actor, requestor, operationId,
                        current(item.questionId(), false), verified);
            }
            recover();
            var result = transaction.execute(status -> evaluateAuto(command, item, actor, requestor,
                    operationId, current(item.questionId(), true), verified));
            if ("APPROVED".equals(result.status())) { ledger.finish(operationId, "CONFIRMED"); }
            return result;
        } finally { gate.leave(); }
    }

    private record VerifiedRevision(String priorApprovalId, List<Long> updateItems) { }

    private VerifiedRevision verifyAutomaticRevision(AutoBatchItem item, String actor, String operationId, boolean dryRun) {
        if (item.rowVersion() == 0) { return null; }
        ReviewModels.Prepared approved;
        long anchorVersion;
        gate.enter();
        try {
            if (dryRun) { assertResolved(); } else { recover(); }
            var question = questions.selectById(item.questionId());
            if (question == null || !"DRAFT".equals(question.getStatus())
                    || !Objects.equals(question.getRowVersion(), item.rowVersion()) || !actor.equals(question.getCreateBy())
                    || !Objects.equals(question.getContentRevisionId(), item.contentRevisionId())
                    || ledger.prepared(operationId) != null || explicitlyGoverned(item.questionId())) { return null; }
            approved = approval(item.questionId());
            anchorVersion = approved == null ? 0 : Long.parseLong(approved.after().rowVersion());
            if (automaticQualification.currentRevisionExistedAt(item.questionId(), item.contentRevisionId(), anchorVersion)) {
                return null;
            }
        } finally { gate.leave(); }
        // Archival objects are read before the row lock. Their immutable revision and approval anchor
        // are checked again when the result is used, along with the fresh question and dependencies.
        List<Long> updates = automaticQualification.verifiedUpdateItems(item, actor, anchorVersion, approved != null);
        return updates.isEmpty() ? null : new VerifiedRevision(approved == null ? null : approved.operationId(), updates);
    }

    private AutoItemResult evaluateAuto(AutoBatchCommand command, AutoBatchItem item, String actor, String requestor,
            String operationId, KbQuestion question, VerifiedRevision verified) {
        Long revision = automaticQualification.currentContentRevisionId(item.questionId());
        String hash = proofs.basis(question);
        Long version = question.getRowVersion();
        String requestHash = KbAutomaticReviewBatch.requestHash(command, item, requestor);
        ReviewModels.Prepared previous = ledger.prepared(operationId);
        if (previous != null || ledger.exception(operationId) != null) {
            if (previous == null || !requestHash.equals(previous.requestHash())) {
                return autoResult(item, operationId, "BLOCKED", "OPERATION_CONFLICT",
                        "此批次题目的操作键已用于其他请求", version, revision, hash, List.of());
            }
            if ("ABORTED".equals(ledger.terminal(operationId).outcome())) {
                return autoResult(item, operationId, "BLOCKED", "OPERATION_ABORTED",
                        "操作已回滚，请核对当前版本后使用新批次键", version, revision, hash, List.of());
            }
            if (revision != null && revision.equals(item.contentRevisionId()) && item.contentHash().equals(hash)
                    && snapshot(question).equals(previous.after()) && currentApproval(question, previous)) {
                return autoResult(item, operationId, "ALREADY_APPROVED", null, null, version, revision, hash, List.of());
            }
            return autoResult(item, operationId, "BLOCKED", "APPROVAL_NO_LONGER_CURRENT",
                    "原系统审校回执已失效，请核对当前题目与撤回记录", version, revision, hash, List.of());
        }
        if (ledger.operations().stream().anyMatch(operation -> KbAutomaticReviewBatch.conflictsWithBatch(operation, command))) {
            return autoResult(item, operationId, "BLOCKED", "BATCH_CONFLICT",
                    "此批次键已绑定另一份清单摘要", version, revision, hash, List.of());
        }
        if (!version.equals(item.rowVersion()) || !Objects.equals(revision, item.contentRevisionId())
                || !hash.equals(item.contentHash())) {
            return autoResult(item, operationId, "BLOCKED", "VERSION_MISMATCH",
                    "行版本、内容修订或完整摘要已变化", version, revision, hash, List.of());
        }
        if ("READY".equals(question.getStatus())) {
            var approved = approval(item.questionId());
            if (approved != null && snapshot(question).equals(approved.after()) && currentApproval(question, approved)) {
                return autoResult(item, approved.operationId(), "ALREADY_READY", null, null, version, revision, hash, List.of());
            }
        }
        if (!"DRAFT".equals(question.getStatus()) || !allowsAutomaticDraft(question, revision, verified)) {
            return autoResult(item, operationId, "BLOCKED", "LIFECYCLE_BLOCKED",
                    "当前草稿有显式治理记录，或缺少与现行共享修订一致的正式录题更新链", version, revision, hash, List.of());
        }
        if (verified != null && ledger.operations().stream()
                .anyMatch(operation -> KbAutomaticReviewBatch.reusesEarlierRevisionEvidence(operation, item)
                        && "CONFIRMED".equals(ledger.terminal(operation.operationId()).outcome()))) {
            return autoResult(item, operationId, "BLOCKED", "STALE_EVIDENCE",
                    "提交或解题证据已用于此题的另一共享修订，请重新采集当前版本证据",
                    version, revision, hash, List.of());
        }
        var checks = new ArrayList<>(automaticQualification.checks(question, actor, item.clientKey()));
        checks.addAll(checks(question, ReviewPolicies.AUTOMATIC));
        var firstFailure = checks.stream().filter(check -> !check.passed()).findFirst();
        if (firstFailure.isPresent()) {
            return autoResult(item, operationId, "BLOCKED", firstFailure.get().code(), firstFailure.get().message(),
                    version, revision, hash, checks);
        }
        if (command.dryRun()) {
            return autoResult(item, operationId, "READY_TO_APPROVE", null, null, version, revision, hash, checks);
        }
        writeAutomaticApproval(command, item, question, requestor, operationId, requestHash, verified);
        return autoResult(item, operationId, "APPROVED", null, null, version + 1, revision, hash, checks);
    }

    private void writeAutomaticApproval(AutoBatchCommand command, AutoBatchItem item, KbQuestion question,
            String requestor, String operationId, String requestHash, VerifiedRevision verified) {
        var before = snapshot(question);
        var after = new ReviewModels.Snapshot(before.questionId(), Long.toString(question.getRowVersion() + 1),
                "READY", before.contentHash(), before.facts());
        var exception = proofs.matching(question);
        var evidence = new ArrayList<>(proofs.evidence(question, exception));
        evidence.addAll(KbAutomaticReviewBatch.evidence(command, item, requestor));
        String reason = verified == null ? "按当前资料制作规则进行系统自动审校"
                : "按当前资料制作规则进行系统自动审校，正式 V2 修订回执：" + verified.updateItems();
        ledger.prepare(new ReviewModels.Prepared(operationId, requestHash, KbAutomaticReviewBatch.ACTION,
                KbAutomaticReviewBatch.SYSTEM_ACTOR, reason, ReviewPolicies.AUTOMATIC,
                before, after, exception == null ? null : exception.exceptionId(), null, List.of(), List.of(),
                List.copyOf(evidence)));
        if (mapper.changeState(question.getId(), question.getRowVersion(), "READY", KbAutomaticReviewBatch.SYSTEM_ACTOR) != 1) {
            throw new ServiceException("题目版本冲突，审校结果待核", 503);
        }
    }

    boolean explicitlyGoverned(Long questionId) {
        String id = questionId.toString();
        return ledger.operations().stream().anyMatch(operation -> {
            if (isApprovalAction(operation.action())) { return false; }
            var terminal = ledger.terminal(operation.operationId());
            return terminal != null && "CONFIRMED".equals(terminal.outcome())
                    && (id.equals(operation.after().questionId()) || operation.affectedAfter() != null
                            && operation.affectedAfter().stream().anyMatch(affected -> id.equals(affected.questionId())));
        });
    }

    private boolean allowsAutomaticDraft(KbQuestion question, long revisionId, VerifiedRevision verified) {
        if (explicitlyGoverned(question.getId())) { return false; }
        var approved = approval(question.getId());
        if (verified != null && Objects.equals(verified.priorApprovalId(), approved == null ? null : approved.operationId())) {
            return true;
        }
        if (approved == null) { return question.getRowVersion() == 0; }
        // The dependency writer can demote the entire impact set, including rows with identical review facts.
        // Permit rechecking only its immediately following draft when the complete previous basis still matches.
        var previous = approved.after();
        var draft = snapshot(question);
        long approvedVersion = Long.parseLong(previous.rowVersion());
        return "READY".equals(previous.status()) && approvedVersion + 1 == question.getRowVersion()
                && previous.contentHash().equals(draft.contentHash()) && previous.facts().equals(draft.facts())
                && automaticQualification.currentRevisionExistedAt(question.getId(), revisionId, approvedVersion)
                && proofs.evidenceValid(approved);
    }

    boolean currentApproval(KbQuestion question, ReviewModels.Prepared approved) {
        return proofs.evidenceValid(approved)
                && mapper.usableIds(List.of(question.getId()), approvalJson(List.of(question.getId()))).contains(question.getId());
    }

    private static AutoItemResult autoResult(AutoBatchItem item, String operationId, String status, String reason,
            String message, Long version, Long revision, String hash, List<ReviewModels.Check> checks) {
        return new AutoItemResult(item.questionId().toString(), item.clientKey(), status, reason, message,
                item.rowVersion().toString(), version == null ? null : version.toString(),
                revision == null ? null : revision.toString(), hash, operationId, List.copyOf(checks));
    }

    /** Caller holds the global gate before opening any transaction. */
    public void recover() {
        recoverGeneration();
    }

    private long recoverGeneration() {
        if (!enabled && !ledger.configured()) { return -1; }
        if (!gate.held()) { throw new IllegalStateException("Review recovery requires outer gate"); }
        requireOutsideTransaction();
        long generation = ledger.generation();
        boolean recovered = false;
        for (ReviewModels.Prepared prepared : ledger.operations()) {
            if (ledger.terminal(prepared.operationId()) != null) { continue; }
            String outcome = transaction.execute(status -> {
                List<ReviewModels.Snapshot> before = new ArrayList<>();
                before.add(prepared.before());
                if (prepared.affectedBefore() != null) { before.addAll(prepared.affectedBefore()); }
                List<ReviewModels.Snapshot> after = new ArrayList<>();
                after.add(prepared.after());
                if (prepared.affectedAfter() != null) { after.addAll(prepared.affectedAfter()); }
                Comparator<ReviewModels.Snapshot> order = Comparator.comparingLong(q -> Long.parseLong(q.questionId()));
                before.sort(order); after.sort(order);
                List<ReviewModels.Snapshot> actual = before.stream().map(q -> snapshot(current(Long.valueOf(q.questionId()), true))).toList();
                if (actual.equals(after)) { return "CONFIRMED"; }
                if (actual.equals(before)) { return "ABORTED"; }
                throw pending(prepared.operationId());
            });
            ledger.finish(prepared.operationId(), outcome);
            recovered = true;
        }
        return recovered ? ledger.generation() : generation;
    }

    /** Pure ledger projection; must run before the paginated mapper's first SQL. */
    public String approvalJson() {
        return currentApprovalProjection().json();
    }

    /** Explicit-ID queries only send the approvals that can match their SQL predicate. */
    public String approvalJson(List<Long> ids) {
        ApprovalProjection current = currentApprovalProjection();
        return ids == null ? current.json() : encodeApprovals(ids, current.byQuestionId());
    }

    private ApprovalProjection currentApprovalProjection() {
        requireEnabled();
        long generation = ledger.generation();
        if (projection != null && generation == projection.generation()) { return projection; }
        List<ReviewModels.Prepared> operations = ledger.operations();
        assertResolved(operations);
        var evidenceValid = proofs.projectionEvidenceValidator(operations);
        List<ReviewModels.Prepared> confirmed = operations.stream()
                .filter(p -> isApprovalAction(p.action()) && ReviewPolicies.supported(p.policyVersion())
                        && "CONFIRMED".equals(ledger.terminal(p.operationId()).outcome())).toList();
        var approvals = Map.copyOf(approvalProjection(confirmed, evidenceValid));
        String json = encodeApprovals(approvals.values().stream());
        if (generation != ledger.generation()) {
            throw new ServiceException("审核账册在查询期间变化，请重试", 503);
        }
        projection = new ApprovalProjection(generation, json, approvals);
        return projection;
    }

    private static Map<String, ReviewModels.Approval> approvalProjection(List<ReviewModels.Prepared> confirmed,
            Predicate<ReviewModels.Prepared> evidenceValid) {
        var approvals = new HashMap<String, ReviewModels.Approval>();
        for (ReviewModels.Prepared prepared : confirmed) {
            if (!evidenceValid.test(prepared)) { continue; }
            ReviewModels.Snapshot after = prepared.after();
            ReviewModels.Approval old = approvals.get(after.questionId());
            if (old == null || Long.parseLong(old.rowVersion()) < Long.parseLong(after.rowVersion()))
                { approvals.put(after.questionId(), new ReviewModels.Approval(after.questionId(),
                        after.rowVersion(), after.contentHash(), after.facts())); }
        }
        return approvals;
    }

    private static String encodeApprovals(List<Long> ids, Map<String, ReviewModels.Approval> approvals) {
        return encodeApprovals(ids.stream().distinct()
                .map(id -> approvals.get(id.toString())).filter(Objects::nonNull));
    }

    private static String encodeApprovals(java.util.stream.Stream<ReviewModels.Approval> approvals) {
        String json = JSON.toJSONString(approvals.sorted(Comparator.comparing(ReviewModels.Approval::questionId)).toList());
        if (json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 8 * 1024 * 1024)
            { throw new ServiceException("审核投影超过已验证上限，需调整查询方案；不会返回截断题库", 503); }
        return json;
    }

    public List<Long> unavailableIds(List<Long> ids) {
        return unavailableIds(ids, false);
    }

    public List<Long> teacherUnavailableIds(List<Long> ids) {
        return unavailableIds(ids, misiaiPublicationEnabled());
    }

    private List<Long> unavailableIds(List<Long> ids, boolean includeMisiai) {
        if (ids == null || ids.size() > 500 || ids.stream().anyMatch(Objects::isNull)) { throw new ServiceException("题单数量最多500且ID不可为空", 400); }
        if (ids.isEmpty()) { return List.of(); }
        requireEnabled();
        gate.enter();
        try {
            List<Long> unique = ids.stream().distinct().toList();
            String approvals = approvalJson(unique);
            var usable = new java.util.HashSet<>(includeMisiai
                    ? mapper.teacherUsableIds(unique, approvals, true) : mapper.usableIds(unique, approvals));
            return unique.stream().filter(id -> !usable.contains(id)).toList();
        } finally { gate.leave(); }
    }

    public void assertUsable(List<Long> ids) {
        requireAvailable(unavailableIds(ids));
    }

    public void assertTeacherUsable(List<Long> ids) {
        requireAvailable(teacherUnavailableIds(ids));
    }

    private static void requireAvailable(List<Long> failed) {
        if (!failed.isEmpty()) { throw new ServiceException("以下题目尚不可正式使用：" + failed, 409); }
    }

    /** The standard and system policies require the complete answer omitted only by the publication policy. */
    public static boolean allowsCatalogApprovalPolicy(String previous, String current) {
        return ReviewPolicies.supported(previous) && ReviewPolicies.supported(current)
                && (java.util.Objects.equals(previous, current)
                    || !ReviewPolicies.PUBLICATION.equals(current));
    }

    /** Process receipts are retained in the ledger; frozen lineage and exceptions form the qualification evidence. */
    public static List<ReviewModels.Evidence> qualificationEvidence(List<ReviewModels.Evidence> evidence) {
        return evidence.stream().filter(item -> !KbAutomaticReviewBatch.isAutomaticEvidence(item)).toList();
    }

    public java.util.Map<Long,ReviewModels.ApprovalEvidence> freezeApprovals(List<Long> ids) {
        if (!gate.held()) { throw new IllegalStateException("Approval freeze requires the outer quality gate"); }
        var result=new java.util.HashMap<Long,ReviewModels.ApprovalEvidence>();
        for (ReviewModels.Prepared p : ledger.operations()) {
            Long id=Long.valueOf(p.after().questionId());
            if (!ids.contains(id) || !isApprovalAction(p.action()) || !ReviewPolicies.supported(p.policyVersion())
                    || ledger.terminal(p.operationId())==null || !"CONFIRMED".equals(ledger.terminal(p.operationId()).outcome())) { continue; }
            var previous=result.get(id);
            if (previous==null || Long.parseLong(previous.rowVersion())<Long.parseLong(p.after().rowVersion()))
                { result.put(id,new ReviewModels.ApprovalEvidence(p.operationId(),p.after().questionId(),p.after().rowVersion(),p.after().contentHash(),
                        p.policyVersion(),p.actor(),p.reason(),p.granularityExceptionId(),p.after().facts(),p.evidence())); }
        }
        return java.util.Map.copyOf(result);
    }

    public ReviewModels.ParentFreeze freezeParent(Long id, Long expectedVersion, String expectedStemHash, String expectedContentHash) {
        KbQuestion parent = current(id, true);
        if (expectedVersion == null || expectedContentHash == null
                || !Objects.equals(expectedVersion, parent.getRowVersion())
                || (expectedStemHash != null && !Objects.equals(expectedStemHash, parent.getStemHash()))
                || !Objects.equals(expectedContentHash, proofs.basis(parent)))
            { throw new ServiceException("母题版本或完整内容摘要已变化，请重新冻结母题", 409); }
        assertUsable(List.of(id));
        ReviewModels.Prepared approval = approval(id);
        if (approval == null) { throw new ServiceException("母题缺少当前正式资格记录", 409); }
        return new ReviewModels.ParentFreeze(id.toString(), parent.getRowVersion().toString(),
                proofs.basis(parent), approval.operationId(), parent, mapper.facts(id));
    }

    public void validateNewUnit(KbQuestion question) { proofs.validateNewUnit(question); }
    public void bindImport(KbQuestion saved, KbQuestion input, String actor, String fingerprint) {
        proofs.bindImport(saved, input, actor, fingerprint);
    }

    void requireAutomaticReviewer() {
        if (!Long.valueOf(automaticReviewUserId).equals(SecurityUtils.getUserId())
                || !SecurityUtils.hasPermi("knowledge:question:approve")
                || !SecurityUtils.hasPermi("knowledge:question:edit")) {
            throw new ServiceException("同版修订须由配置的资料账号使用既有题目编辑与批准权限", 403);
        }
        requireEnabled();
        if (!automaticApprovalEnabled) {
            throw new ServiceException("系统自动审校暂不可用", 503);
        }
        requireOutsideTransaction();
    }

    List<ReviewModels.Check> revisionChecks(KbQuestion question, boolean sameBasisException) {
        return checks(question, ReviewPolicies.STANDARD, sameBasisException);
    }

    private List<ReviewModels.Check> checks(KbQuestion question, String policy) {
        return checks(question, policy, false);
    }

    private List<ReviewModels.Check> checks(KbQuestion question, String policy, boolean sameBasisException) {
        List<ReviewModels.Check> checks = new ArrayList<>();
        checks.add(new ReviewModels.Check("CONTENT", "题干须有完整可见内容", QuestionContentRules.hasContent(question.getStemHtml())));
        checks.add(new ReviewModels.Check("CLASSIFICATION", "须填写学科、内容类型和题型", notBlank(question.getSubject())
                && notBlank(question.getContentKind()) && notBlank(question.getQuestionType())));
        boolean hasKnowledgePoints = !question.getKpIds().isEmpty();
        checks.add(new ReviewModels.Check("KNOWLEDGE_POINT", "须填写考点", hasKnowledgePoints));
        checks.add(new ReviewModels.Check("CHAPTER", "每个考点须挂同学科已确认教材的具体章节",
                hasKnowledgePoints && mapper.invalidBindings(question.getId()) == 0));
        if ("DERIVED".equals(question.getCreationKind())) {
            checks.add(new ReviewModels.Check("ORIGIN", "派生题须有已验证的冻结母题证据", proofs.derivedEvidence(question)));
        }
        checks.add(new ReviewModels.Check("ANSWER", ReviewPolicies.PUBLICATION.equals(policy)
                ? "允许未提供答案；已有答案须有效完整" : "练习须有完整答案", ReviewPolicies.answerValid(question, policy)));
        checks.add(new ReviewModels.Check("ASSETS", "必要资产须完整且READY", mapper.invalidAssets(question.getId()) == 0));
        int count = KbHtmlLayout.validateParts(question.getStemHtml(), question.getAnswerHtml(), question.getAnalysisHtml()).itemCount();
        checks.add(new ReviewModels.Check("GRANULARITY", "计算练习需至少3道完整小题或有效专项例外", !"CALCULATION".equals(question.getQuestionType()) || count >= 3 || sameBasisException || hasException(question)));
        dictionary.validate("kb_subject", question.getSubject(), "学科");
        dictionary.validate("kb_question_type", question.getQuestionType(), "题型");
        return List.copyOf(checks);
    }

    private boolean hasException(KbQuestion question) {
        if ("DRAFT".equals(question.getStatus())) { return proofs.matching(question) != null; }
        ReviewModels.Prepared approved = approval(question.getId());
        return approved != null && snapshot(question).equals(approved.after())
                && approved.granularityExceptionId() != null && proofs.evidenceValid(approved);
    }

    KbQuestion current(Long id, boolean lock) {
        KbQuestion question = lock ? questions.lockById(id) : questions.selectById(id);
        if (question == null) { throw new ServiceException("题目不存在", 404); }
        question.setKpIds(questions.selectKpIds(id));
        question.setAssetIds(questions.selectAssetIds(id));
        return question;
    }

    ReviewModels.Snapshot snapshot(KbQuestion question) {
        return new ReviewModels.Snapshot(question.getId().toString(), question.getRowVersion().toString(),
                question.getStatus(), KbQuestionFingerprint.content(question), mapper.facts(question.getId()));
    }

    ReviewModels.Prepared approval(Long id) {
        return ledger.operations().stream().filter(p -> isApprovalAction(p.action()) && ReviewPolicies.supported(p.policyVersion())
                && id.toString().equals(p.after().questionId()) && ledger.terminal(p.operationId()) != null
                && "CONFIRMED".equals(ledger.terminal(p.operationId()).outcome()))
                .max(Comparator.comparingLong(p -> Long.parseLong(p.after().rowVersion()))).orElse(null);
    }

    private ReviewModels.Receipt receipt(ReviewModels.Prepared value, String outcome) {
        KbQuestion current = questions.selectById(Long.valueOf(value.after().questionId()));
        return new ReviewModels.Receipt(value.operationId(), value.action(), value.after().questionId(),
                value.before().rowVersion(), value.after().rowVersion(), value.after().status(),
                value.after().contentHash(), value.policyVersion(), value.actor(), value.reason(), outcome,
                current == null ? null : current.getRowVersion().toString(), current == null ? null : current.getStatus(),
                value.reasonCategory(), value.affectedAfter() == null ? List.of() : value.affectedAfter().stream().map(ReviewModels.Snapshot::questionId).toList());
    }

    private void assertResolved() {
        assertResolved(ledger.operations());
    }

    private void assertResolved(List<ReviewModels.Prepared> operations) {
        if (operations.stream().anyMatch(p -> ledger.terminal(p.operationId()) == null))
            { throw unresolvedApproval(); }
    }

    private static ServiceException unresolvedApproval() {
        return new ServiceException("存在未决审核操作，请同键重试完成对账", 503);
    }

    private void requireEnabled() { if (!enabled) { throw new ServiceException("质量审批尚未启用，需完成隔离验收后配置", 503); } }
    private static boolean notBlank(String value) { return value != null && !value.isBlank(); }
    private static void requireOutsideTransaction() {
        if (TransactionSynchronizationManager.isActualTransactionActive()) { throw new IllegalStateException("Review gate must precede the outermost transaction"); }
    }
    private static ServiceException pending(String operationId) { return new ServiceException("审核操作待对账，请保留operationId重试：" + operationId, 503); }
    private static void validateCommand(ReviewModels.Command command) {
        if (command == null || !notBlank(command.operationId()) || command.operationId().length() > 128
                || command.expectedRowVersion() == null || command.expectedRowVersion() < 0
                || !notBlank(command.reason()) || command.reason().length() > 2000)
            { throw new ServiceException("审核需稳定operationId、当前版本及1至2000字符原因", 400); }
    }
}
