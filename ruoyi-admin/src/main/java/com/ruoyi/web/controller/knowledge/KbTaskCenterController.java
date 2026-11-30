package com.ruoyi.web.controller.knowledge;

import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.utils.file.FileUtils;
import com.ruoyi.knowledge.storage.IKbAssetService;
import com.ruoyi.knowledge.taskcenter.TaskCenterCatalog;
import com.ruoyi.knowledge.taskcenter.TaskCenterDraftService;
import com.ruoyi.knowledge.taskcenter.TaskCenterExecutionService;
import com.ruoyi.knowledge.taskcenter.TaskCenterModels;
import com.ruoyi.knowledge.taskcenter.TaskCenterTaskService;
import com.ruoyi.knowledge.taskcenter.TaskCenterContinuationService;
import com.ruoyi.knowledge.taskcenter.TaskCenterHistoryService;
import com.ruoyi.knowledge.taskcenter.TaskCenterInputService;
import com.ruoyi.web.core.docs.CoreApi;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.io.InputStream;
import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** Thin user transport and separately authenticated outbound Mac protocol. Disabled unless explicitly configured. */
@RestController
@RequestMapping("/knowledge/task-center")
@ConditionalOnProperty(prefix="knowledge.task-center", name="enabled", havingValue="true")
public class KbTaskCenterController extends BaseController {
    private final TaskCenterCatalog catalog;
    private final TaskCenterDraftService drafts;
    private final TaskCenterTaskService tasks;
    private final TaskCenterExecutionService execution;
    private final IKbAssetService assets;
    private final TaskCenterContinuationService continuations;
    private final TaskCenterHistoryService history;
    private final TaskCenterInputService inputs;
    private final com.ruoyi.knowledge.taskcenter.TaskCenterWithdrawal withdrawal;
    private final com.ruoyi.knowledge.taskcenter.TaskCenterInputRequests inputRequests;
    public KbTaskCenterController(TaskCenterCatalog catalog, TaskCenterDraftService drafts, TaskCenterTaskService tasks,
            TaskCenterExecutionService execution, IKbAssetService assets, TaskCenterContinuationService continuations, TaskCenterHistoryService history, TaskCenterInputService inputs,
            com.ruoyi.knowledge.taskcenter.TaskCenterWithdrawal withdrawal, com.ruoyi.knowledge.taskcenter.TaskCenterInputRequests inputRequests) {
        this.catalog = catalog; this.drafts = drafts; this.tasks = tasks; this.execution = execution; this.assets = assets; this.continuations=continuations; this.history=history; this.inputs=inputs; this.withdrawal=withdrawal; this.inputRequests=inputRequests;
    }
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public AjaxResult invalidRequest(MethodArgumentNotValidException error) {
        var field = error.getBindingResult().getFieldError();
        return AjaxResult.error(400, field == null ? "请求参数无效" : "请求字段无效：" + field.getField());
    }

    @GetMapping("/skills")
    @PreAuthorize("@ss.hasPermi('knowledge:client:query')")
    @CoreApi(value="taskCenter.listSkills", response=TaskCenterModels.Skill.class, shape=CoreApi.Shape.ARRAY, published=false)
    public AjaxResult skills(@RequestParam(required=false) String keyword, @RequestParam(required=false) String subject) {
        return success(catalog.list(keyword, subject));
    }
    @GetMapping("/skills/{skillId}/schema")
    @PreAuthorize("@ss.hasPermi('knowledge:client:query')")
    @CoreApi(value="taskCenter.getSkillSchema", response=TaskCenterModels.SkillSchema.class, published=false)
    public AjaxResult schema(@PathVariable String skillId, @RequestParam(required=false) String version,
            @RequestParam(required=false) String subject) {
        return success(catalog.schema(skillId, version, subject));
    }
    @PostMapping("/drafts")
    @PreAuthorize("@ss.hasPermi('knowledge:client:submit')")
    @CoreApi(value="taskCenter.createDraft", response=TaskCenterModels.DraftView.class, published=false)
    public AjaxResult createDraft(@Valid @RequestBody TaskCenterModels.DraftCreate body) { return success(drafts.create(body)); }
    @GetMapping("/draft-operations/{operationKey}")
    @PreAuthorize("@ss.hasPermi('knowledge:client:query')")
    @CoreApi(value="taskCenter.getDraftCreateOperation", response=TaskCenterModels.DraftView.class, published=false)
    public AjaxResult draftOperation(@PathVariable String operationKey) { return success(drafts.createOperation(operationKey)); }
    @GetMapping("/drafts/{id}")
    @PreAuthorize("@ss.hasPermi('knowledge:client:query')")
    @CoreApi(value="taskCenter.getDraft", response=TaskCenterModels.DraftView.class, published=false)
    public AjaxResult draft(@PathVariable String id) { return success(drafts.get(id)); }
    @PostMapping("/drafts/{id}/messages")
    @PreAuthorize("@ss.hasPermi('knowledge:client:submit')")
    @CoreApi(value="taskCenter.addDraftMessage", response=TaskCenterModels.DraftView.class, published=false)
    public AjaxResult message(@PathVariable String id, @Valid @RequestBody TaskCenterModels.DraftMessage body) { return success(drafts.message(id, body)); }
    @GetMapping("/drafts/{id}/message-operations/{operationKey}")
    @PreAuthorize("@ss.hasPermi('knowledge:client:query')")
    @CoreApi(value="taskCenter.getDraftMessageOperation", response=TaskCenterModels.DraftView.class, published=false)
    public AjaxResult messageOperation(@PathVariable String id, @PathVariable String operationKey) {
        return success(drafts.messageOperation(id, operationKey));
    }
    @PostMapping("/drafts/{id}/close")
    @PreAuthorize("@ss.hasPermi('knowledge:client:submit')")
    @CoreApi(value="taskCenter.closeDraft", response=TaskCenterModels.DraftView.class, published=false)
    public AjaxResult close(@PathVariable String id, @Valid @RequestBody TaskCenterModels.DraftClose body) { return success(drafts.close(id, body)); }
    @PostMapping("/drafts/{id}/resolutions")
    @PreAuthorize("@ss.hasPermi('knowledge:client:execute')")
    @CoreApi(value="taskCenter.resolveDraft", response=TaskCenterModels.DraftView.class, published=false)
    public AjaxResult resolve(@PathVariable String id, @Valid @RequestBody TaskCenterModels.DraftResolution body) { return success(drafts.resolve(id, body)); }
    @PostMapping("/drafts/{id}/heartbeat")
    @PreAuthorize("@ss.hasPermi('knowledge:client:execute')")
    @CoreApi(value="taskCenter.heartbeatDraft", response=TaskCenterModels.Assignment.class, published=false)
    public AjaxResult heartbeatDraft(@PathVariable String id, @Valid @RequestBody TaskCenterModels.LeaseRequest body) { return success(drafts.heartbeat(id, body, false)); }
    @PostMapping("/drafts/{id}/recover")
    @PreAuthorize("@ss.hasPermi('knowledge:client:execute')")
    @CoreApi(value="taskCenter.recoverDraft", response=TaskCenterModels.Assignment.class, published=false)
    public AjaxResult recoverDraft(@PathVariable String id, @Valid @RequestBody TaskCenterModels.LeaseRequest body) { return success(drafts.heartbeat(id, body, true)); }
    @PostMapping("/tasks")
    @PreAuthorize("@ss.hasPermi('knowledge:client:submit')")
    @CoreApi(value="taskCenter.submit", response=TaskCenterModels.Receipt.class, published=false)
    public AjaxResult submit(@Valid @RequestBody TaskCenterModels.Submit body) { return success(tasks.submit(body)); }
    @PostMapping("/product-reference-tasks")
    @PreAuthorize("@ss.hasPermi('knowledge:client:submit') and @ss.hasPermi('knowledge:product:query') and @ss.hasPermi('knowledge:asset:download')")
    @CoreApi(value="taskTask.fromProductVersion", response=TaskCenterModels.Receipt.class, published=false)
    public AjaxResult submitProductReference(@Valid @RequestBody TaskCenterModels.ProductReferenceSubmit body) {
        return success(tasks.submitProductReference(body));
    }

    @GetMapping("/tasks")
    @PreAuthorize("@ss.hasPermi('knowledge:client:query')")
    @CoreApi(value="taskCenter.list", response=TaskCenterModels.TaskPage.class, published=false)
    public AjaxResult list(@RequestParam(defaultValue="1") int pageNum, @RequestParam(defaultValue="20") int pageSize, @RequestParam(required=false) String state, @RequestParam(required=false) String skillId, @RequestParam(required=false) String origin, @RequestParam(required=false) String keyword) { return success(tasks.list(pageNum, pageSize, state, skillId, origin, keyword)); }
    @GetMapping("/tasks/{id}")
    @PreAuthorize("@ss.hasPermi('knowledge:client:query')")
    @CoreApi(value="taskCenter.get", response=TaskCenterModels.TaskView.class, published=false)
    public AjaxResult get(@PathVariable String id) { return success(tasks.get(id)); }
    @GetMapping("/submission-operations/{operationKey}")
    @PreAuthorize("@ss.hasPermi('knowledge:client:query')")
    @CoreApi(value="taskCenter.getSubmissionOperation", response=TaskCenterModels.Receipt.class, published=false)
    public AjaxResult submissionOperation(@PathVariable String operationKey) { return success(tasks.submissionOperation(operationKey)); }
    @GetMapping("/tasks/{id}/operations/{operationKey}")
    @PreAuthorize("@ss.hasPermi('knowledge:client:query')")
    @CoreApi(value="taskCenter.getOperation", response=TaskCenterModels.Receipt.class, published=false)
    public AjaxResult operation(@PathVariable String id, @PathVariable String operationKey) { return success(tasks.operation(id, operationKey)); }
    @GetMapping("/dispatch/current")
    @PreAuthorize("@ss.hasPermi('knowledge:client:execute')")
    @CoreApi(value="taskCenter.getCurrentAssignment", response=TaskCenterModels.Assignment.class, published=false)
    public AjaxResult current(@RequestParam String executorId) { return success(execution.current(executorId)); }
    @PostMapping("/dispatch/claim")
    @PreAuthorize("@ss.hasPermi('knowledge:client:execute')")
    @CoreApi(value="taskCenter.claimWork", response=TaskCenterModels.Assignment.class, published=false)
    public AjaxResult claim(@Valid @RequestBody TaskCenterModels.Claim body) { return success(execution.claim(body)); }
    @PostMapping("/executions/{id}/heartbeat")
    @PreAuthorize("@ss.hasPermi('knowledge:client:execute')")
    @CoreApi(value="taskCenter.heartbeat", response=TaskCenterModels.Assignment.class, published=false)
    public AjaxResult heartbeat(@PathVariable String id, @Valid @RequestBody TaskCenterModels.LeaseRequest body) { return success(execution.heartbeat(id, body, false)); }
    @PostMapping("/executions/{id}/recover")
    @PreAuthorize("@ss.hasPermi('knowledge:client:execute')")
    @CoreApi(value="taskCenter.recover", response=TaskCenterModels.Assignment.class, published=false)
    public AjaxResult recover(@PathVariable String id, @Valid @RequestBody TaskCenterModels.LeaseRequest body) { return success(execution.heartbeat(id, body, true)); }
    @PostMapping("/executions/{id}/progress")
    @PreAuthorize("@ss.hasPermi('knowledge:client:execute')")
    @CoreApi(value="taskCenter.progress", response=TaskCenterModels.EventReceipt.class, published=false)
    public AjaxResult progress(@PathVariable String id, @Valid @RequestBody TaskCenterModels.Progress body) { return success(execution.progress(id, body)); }
    @PostMapping("/executions/{id}/agent-checkpoints")
    @PreAuthorize("@ss.hasPermi('knowledge:client:execute')")
    @CoreApi(value="taskCenter.agentCheckpoint", response=TaskCenterModels.EventReceipt.class, published=false)
    public AjaxResult agentCheckpoint(@PathVariable String id, @Valid @RequestBody TaskCenterModels.AgentCheckpoint body) {
        return success(execution.checkpoint(id, body));
    }

    @PostMapping("/executions/{id}/input-requests")
    @PreAuthorize("@ss.hasPermi('knowledge:client:execute')")
    @CoreApi(value="taskCenter.requestExecutionInput", response=TaskCenterModels.EventReceipt.class, published=false)
    public AjaxResult requestInput(@PathVariable String id, @Valid @RequestBody TaskCenterModels.InputRequest body) {
        return success(execution.requestInput(id, body));
    }

    @PostMapping("/tasks/{id}/input-answers")
    @PreAuthorize("@ss.hasPermi('knowledge:client:submit')")
    @CoreApi(value="taskCenter.answerExecutionInput", response=TaskCenterModels.Receipt.class, published=false)
    public AjaxResult answerInput(@PathVariable String id, @Valid @RequestBody TaskCenterModels.InputAnswer body) {
        return success(inputRequests.answer(id, body));
    }

    @PostMapping("/executions/{id}/results")
    @PreAuthorize("@ss.hasPermi('knowledge:client:execute')")
    @CoreApi(value="taskCenter.submitResult", response=TaskCenterModels.EventReceipt.class, published=false)
    public AjaxResult submitResult(@PathVariable String id, @Valid @RequestBody TaskCenterModels.ResultRequest body) { return success(execution.result(id, body)); }
    @PostMapping("/executions/{id}/failures")
    @PreAuthorize("@ss.hasPermi('knowledge:client:execute')")
    @CoreApi(value="taskCenter.fail", response=TaskCenterModels.EventReceipt.class, published=false)
    public AjaxResult fail(@PathVariable String id, @Valid @RequestBody TaskCenterModels.Failure body) { return success(execution.failure(id, body)); }
    @GetMapping("/executions/{id}/events/{eventKey}")
    @PreAuthorize("@ss.hasPermi('knowledge:client:execute')")
    @CoreApi(value="taskCenter.getExecutionEvent", response=TaskCenterModels.EventView.class, published=false)
    public AjaxResult event(@PathVariable String id, @PathVariable String eventKey) { return success(execution.event(id, eventKey)); }
    @PostMapping("/tasks/{id}/withdraw")
    @PreAuthorize("@ss.hasPermi('knowledge:client:submit')")
    @CoreApi(value="taskCenter.withdrawToDraft", response=TaskCenterModels.Receipt.class, published=false)
    public AjaxResult withdraw(@PathVariable String id, @Valid @RequestBody TaskCenterModels.Withdraw body) {
        return success(withdrawal.withdraw(id, body));
    }
    @PostMapping("/tasks/{id}/continue")
    @PreAuthorize("@ss.hasPermi('knowledge:client:submit')")
    @CoreApi(value="taskCenter.continue", response=TaskCenterModels.Receipt.class, published=false)
    public AjaxResult continueTask(@PathVariable String id,@Valid @RequestBody TaskCenterModels.Continue body) { return success(continuations.continueTask(id,body)); }
    @GetMapping("/tasks/{id}/rounds")
    @PreAuthorize("@ss.hasAnyPermi('knowledge:client:query,knowledge:client:execute')")
    @CoreApi(value="taskCenter.listRounds", response=TaskCenterModels.RoundPage.class, published=false)
    public AjaxResult rounds(@PathVariable String id,@RequestParam(defaultValue="1") int pageNum,@RequestParam(defaultValue="20") int pageSize,
            @RequestParam(required=false) String executorId,@RequestParam(required=false) String executionId) { return success(history.rounds(id,pageNum,pageSize,executorId,executionId)); }
    @PostMapping("/tasks/{id}/confirm")
    @PreAuthorize("@ss.hasPermi('knowledge:client:submit')")
    @CoreApi(value="taskCenter.confirm", response=TaskCenterModels.Receipt.class, published=false)
    public AjaxResult confirm(@PathVariable String id, @Valid @RequestBody TaskCenterModels.Confirm body) { return success(tasks.confirm(id, body)); }
    @PostMapping("/tasks/{id}/feedback")
    @PreAuthorize("@ss.hasPermi('knowledge:client:submit')")
    @CoreApi(value="taskCenter.addFeedback", response=TaskCenterModels.Receipt.class, published=false)
    public AjaxResult feedback(@PathVariable String id, @Valid @RequestBody TaskCenterModels.Feedback body) { return success(tasks.feedback(id, body)); }
    @PostMapping("/tasks/{id}/rework")
    @PreAuthorize("@ss.hasPermi('knowledge:client:submit')")
    @CoreApi(value="taskCenter.rework", response=TaskCenterModels.Receipt.class, published=false)
    public AjaxResult rework(@PathVariable String id, @Valid @RequestBody TaskCenterModels.Rework body) { return success(tasks.rework(id, body)); }
    @PostMapping("/tasks/{id}/terminate")
    @PreAuthorize("@ss.hasPermi('knowledge:client:submit')")
    @CoreApi(value="taskCenter.terminate", response=TaskCenterModels.Receipt.class, published=false)
    public AjaxResult terminate(@PathVariable String id, @Valid @RequestBody TaskCenterModels.Terminate body) { return success(tasks.terminate(id, body)); }
    @PostMapping("/tasks/{id}/reassign")
    @PreAuthorize("@ss.hasPermi('knowledge:client:submit')")
    @CoreApi(value="taskCenter.reassign", response=TaskCenterModels.Receipt.class, published=false)
    public AjaxResult reassign(@PathVariable String id, @Valid @RequestBody TaskCenterModels.Reassign body) { return success(tasks.reassign(id, body)); }
    @GetMapping("/tasks/{id}/results")
    @PreAuthorize("@ss.hasPermi('knowledge:client:query')")
    @CoreApi(value="taskCenter.listResults", response=TaskCenterModels.ResultPage.class, published=false)
    public AjaxResult results(@PathVariable String id, @RequestParam(defaultValue="1") int pageNum, @RequestParam(defaultValue="20") int pageSize) { return success(tasks.results(id, pageNum, pageSize)); }
    @GetMapping("/tasks/{id}/results/{resultId}")
    @PreAuthorize("@ss.hasPermi('knowledge:client:query')")
    @CoreApi(value="taskCenter.getResult", response=TaskCenterModels.ResultView.class, published=false)
    public AjaxResult getResult(@PathVariable String id, @PathVariable String resultId) { return success(tasks.result(id, resultId)); }
    @GetMapping("/tasks/{id}/events")
    @PreAuthorize("@ss.hasPermi('knowledge:client:query')")
    @CoreApi(value="taskCenter.listEvents", response=TaskCenterModels.ActionPage.class, published=false)
    public AjaxResult events(@PathVariable String id, @RequestParam(defaultValue="1") int pageNum, @RequestParam(defaultValue="20") int pageSize) { return success(tasks.events(id, pageNum, pageSize)); }
    @PostMapping(value="/executions/{id}/assets", consumes="multipart/form-data")
    @PreAuthorize("@ss.hasPermi('knowledge:client:execute')")
    @CoreApi(value="taskCenter.uploadOutputAsset", response=TaskCenterModels.OutputAsset.class, published=false)
    public AjaxResult upload(@PathVariable String id, @RequestParam MultipartFile file, @RequestParam String executorId,
            @RequestParam String epoch, @RequestParam String leaseToken, @RequestParam String inputHash, @RequestParam String operationKey) throws Exception {
        return success(execution.upload(id, new TaskCenterModels.LeaseRequest(new TaskCenterModels.Lease(executorId, epoch, leaseToken), inputHash, null, null), operationKey, file));
    }
    @GetMapping("/tasks/{id}/files/{fileId}")
    @PreAuthorize("@ss.hasAnyPermi('knowledge:client:query,knowledge:client:execute')")
    @CoreApi(value="taskCenter.getFile", response=byte[].class, shape=CoreApi.Shape.BINARY, mediaType="application/octet-stream", published=false)
    public void file(@PathVariable String id, @PathVariable String fileId, @RequestParam(defaultValue="download") String disposition, @RequestParam(required=false) String executorId, @RequestParam(required=false) String executionId, HttpServletResponse response) throws Exception {
        var file = history.file(id,fileId,executorId,executionId);
        try (InputStream input = assets.openTaskContent(file.assetId)) {
            boolean inline = "inline".equals(disposition) && Set.of("application/pdf", "image/png", "image/jpeg", "image/webp").contains(file.contentType);
            response.setContentType(file.contentType); response.setContentLengthLong(file.fileSize); response.setHeader("Cache-Control", "private, no-store");
            response.setHeader("X-Content-Type-Options", "nosniff"); response.setHeader("Content-Security-Policy", "sandbox; default-src 'none'");
            if (inline) { response.setHeader("Content-Disposition", "inline"); } else { FileUtils.setAttachmentResponseHeader(response, file.fileName); }
            input.transferTo(response.getOutputStream());
        }
    }
    @PostMapping("/executions/{id}/reference-resources/{referenceId}/content")
    @PreAuthorize("@ss.hasPermi('knowledge:client:execute')")
    @CoreApi(value="taskExecution.readReferenceResource", response=byte[].class, shape=CoreApi.Shape.BINARY,
            mediaType="application/octet-stream", published=false)
    public void reference(@PathVariable String id, @PathVariable String referenceId,
            @Valid @RequestBody TaskCenterModels.LeaseRequest body, HttpServletResponse response) throws Exception {
        var file = execution.referenceFile(id, referenceId, body);
        try (InputStream input = assets.openContent(Long.valueOf(file.assetId()))) {
            response.setContentType(file.contentType());
            response.setContentLengthLong(file.size());
            response.setHeader("Cache-Control", "private, no-store");
            response.setHeader("X-Content-Type-Options", "nosniff");
            response.setHeader("Content-Security-Policy", "sandbox; default-src 'none'");
            FileUtils.setAttachmentResponseHeader(response, file.name());
            input.transferTo(response.getOutputStream());
        }
    }

    @GetMapping("/executions/{id}/inputs/{assetId}")
    @PreAuthorize("@ss.hasPermi('knowledge:client:execute')")
    @CoreApi(value="taskCenter.getInputFile", response=byte[].class, shape=CoreApi.Shape.BINARY, mediaType="application/octet-stream", published=false)
    public void input(@PathVariable String id, @PathVariable String assetId, @RequestParam String executorId, HttpServletResponse response) throws Exception {
        var file=inputs.file(id,assetId,executorId);
        try (InputStream input = assets.openTaskContent(Long.valueOf(file.assetId()))) {
            response.setContentType("application/octet-stream"); response.setContentLengthLong(file.size());
            response.setHeader("Cache-Control", "private, no-store");
            response.setHeader("X-Content-Type-Options", "nosniff");
            response.setHeader("Content-Security-Policy", "sandbox; default-src 'none'");
            FileUtils.setAttachmentResponseHeader(response, file.name());
            input.transferTo(response.getOutputStream());
        }
    }
}
