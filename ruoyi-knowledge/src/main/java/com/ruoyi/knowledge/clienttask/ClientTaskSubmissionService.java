package com.ruoyi.knowledge.clienttask;

import com.ruoyi.knowledge.clienttask.mapper.ClientTaskMapper;

import com.ruoyi.common.utils.SecurityUtils;
import java.util.List;
import java.util.Objects;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static com.ruoyi.knowledge.clienttask.ClientTaskSupport.check;
import static com.ruoyi.knowledge.clienttask.ClientTaskSupport.id;
import static com.ruoyi.knowledge.clienttask.ClientTaskSupport.numeric;
import static com.ruoyi.knowledge.clienttask.ClientTaskSupport.hash;
import static com.ruoyi.knowledge.clienttask.ClientTaskSupport.canonical;

/** One DB transaction creates immutable input, its asset refs and a claimable execution. */
@Service
public class ClientTaskSubmissionService {
    private final ClientTaskMapper mapper;
    private final ClientTaskInputValidator validator;
    private final TransactionTemplate transactions;
    public ClientTaskSubmissionService(ClientTaskMapper mapper, ClientTaskInputValidator validator,
            PlatformTransactionManager transactionManager) {
        this.mapper = mapper; this.validator = validator; this.transactions = new TransactionTemplate(transactionManager);
    }
    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.beans.factory.ObjectProvider<com.ruoyi.knowledge.taskcenter.TaskCenterLegacyAdapter> taskCenter;
    public ClientTaskModels.Receipt submit(ClientTaskModels.Submit request) {
        var adapter = taskCenter == null ? null : taskCenter.getIfAvailable();
        if (adapter != null && (request.workOrderId() == null || adapter.canonical(request.workOrderId()))) { return adapter.submit(request); }
        String owner = String.valueOf(SecurityUtils.getUserId());
        check(request != null && request.operationKey() != null && request.operationKey().matches("[A-Za-z0-9_.:-]{1,128}"), "提交键无效", 400);
        String requestHash = hash(canonical(request));
        try { return transactions.execute(status -> accept(request, owner, requestHash)); }
        catch (DuplicateKeyException ex) {
            var old = mapper.submissionByKey(owner, request.operationKey());
            if (old == null) { throw ex; }
            return existing(old, requestHash);
        }
    }
    private ClientTaskModels.Receipt accept(ClientTaskModels.Submit request, String owner, String requestHash) {
        var old = mapper.submissionByKey(owner, request.operationKey());
        if (old != null) { return existing(old, requestHash); }
        String templateSnapshot = validator.validate(request.config(), SecurityUtils.getUsername());
        var work = request.workOrderId() == null ? null : mapper.lockWork(request.workOrderId());
        if (request.workOrderId() != null) {
            check(work != null && owner.equals(work.ownerUserId), "制作记录不存在或无权", 403);
            check(request.baseRevision() != null && work.revision == request.baseRevision(), "制作记录版本已变化", 409);
            check(work.taskType.equals(request.config().mode()), "修改时不能改变资料处理类型", 400);
        }
        long now = System.currentTimeMillis();
        String workId = work == null ? id() : work.id, submissionId = id(), executionId = id();
        int revision = work == null ? 1 : work.revision + 1;
        String title = request.config().title();
        if (title == null || title.isBlank()) { title = label(request.config().mode()) + " · " + workId.substring(0, 8); }
        if (work == null) { mapper.insertWork(newWork(workId, owner, request.config().mode(), title, submissionId, executionId, now)); }
        else { mapper.supersede(work.currentExecutionId); mapper.reviseWork(workId, submissionId, executionId, revision, title, now); }
        var submission = new ClientTaskRows.Submission();
        submission.id = submissionId; submission.workOrderId = workId; submission.ownerUserId = owner; submission.revision = revision;
        submission.operationKey = request.operationKey(); submission.requestHash = requestHash; submission.configJson = canonical(request.config());
        submission.inputHash = hash(submission.configJson); submission.templateSnapshotJson = templateSnapshot; submission.createdAt = now;
        if (request.config().templates() != null && request.config().templates().layoutVersionId() != null) {
            submission.layoutVersionId = numeric(request.config().templates().layoutVersionId());
        }
        mapper.insertSubmission(submission);
        for (var asset : request.config().attachments() == null ? List.<ClientTaskModels.Attachment>of() : request.config().attachments()) {
            mapper.insertInputAsset(submissionId, numeric(asset.assetId()), asset.order());
        }
        mapper.insertExecution(newExecution(executionId, submissionId, workId, now));
        return new ClientTaskModels.Receipt(workId, submissionId, executionId, revision, "QUEUED", false);
    }
    private ClientTaskModels.Receipt existing(ClientTaskRows.Submission submission, String requestHash) {
        check(Objects.equals(submission.requestHash, requestHash), "提交键已用于不同内容", 409);
        var work = mapper.work(submission.workOrderId);
        return new ClientTaskModels.Receipt(work.id, submission.id, executionFor(submission.id), submission.revision,
                work.currentSubmissionId.equals(submission.id) ? work.state : "HISTORICAL", true);
    }
    private String executionFor(String submissionId) { return mapper.executionBySubmission(submissionId).id; }
    private ClientTaskRows.Work newWork(String id, String owner, String mode, String title, String submission, String execution, long now) {
        var row = new ClientTaskRows.Work(); row.id = id; row.ownerUserId = owner; row.ownerUsername = SecurityUtils.getUsername();
        row.taskType = mode; row.displayTitle = title; row.state = "QUEUED"; row.currentSubmissionId = submission;
        row.currentExecutionId = execution; row.revision = 1; row.rowVersion = 1; row.stageMessage = "等待执行端领取";
        row.createdAt = now; row.updatedAt = now; return row;
    }
    private ClientTaskRows.Execution newExecution(String id, String submission, String work, long now) {
        var row = new ClientTaskRows.Execution(); row.id = id; row.submissionId = submission; row.workOrderId = work;
        row.state = "QUEUED"; row.epoch = 1; row.createdAt = now; row.updatedAt = now; return row;
    }
    private static String label(String mode) {
        return switch (mode) { case "PRACTICE" -> "专项练习"; case "VARIANT" -> "举一反三"; case "INTAKE" -> "题目录入"; default -> "错题收集"; };
    }
}
