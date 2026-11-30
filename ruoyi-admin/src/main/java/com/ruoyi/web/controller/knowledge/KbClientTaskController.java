package com.ruoyi.web.controller.knowledge;

import com.ruoyi.common.annotation.Log;
import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.enums.BusinessType;
import com.ruoyi.common.utils.file.FileUtils;
import com.ruoyi.knowledge.clienttask.ClientTaskExecutionService;
import com.ruoyi.knowledge.clienttask.ClientTaskModels;
import com.ruoyi.knowledge.clienttask.ClientTaskQueryService;
import com.ruoyi.knowledge.clienttask.ClientTaskSubmissionService;
import com.ruoyi.knowledge.layout.IKbRenderService;
import com.ruoyi.knowledge.storage.IKbAssetService;
import com.ruoyi.web.core.docs.CoreApi;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.io.InputStream;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** User task transport and a separately authorized outbound executor protocol. */
@RestController
@RequestMapping("/knowledge/client")
public class KbClientTaskController extends BaseController {
    private final ClientTaskSubmissionService submissions;
    private final ClientTaskQueryService queries;
    private final ClientTaskExecutionService execution;
    private final IKbAssetService assets;
    private final IKbRenderService renders;
    public KbClientTaskController(ClientTaskSubmissionService submissions, ClientTaskQueryService queries,
            ClientTaskExecutionService execution, IKbAssetService assets, IKbRenderService renders) {
        this.submissions = submissions; this.queries = queries; this.execution = execution; this.assets = assets; this.renders = renders;
    }
    @PostMapping("/tasks")
    @PreAuthorize("@ss.hasPermi('knowledge:client:submit')")
    @Log(title="发布制作任务", businessType=BusinessType.INSERT)
    @CoreApi(value="clientTask.submit", response=ClientTaskModels.Receipt.class, published=false)
    public AjaxResult submit(@Valid @RequestBody ClientTaskModels.Submit body) { return success(submissions.submit(body)); }
    @GetMapping("/tasks")
    @PreAuthorize("@ss.hasPermi('knowledge:client:query')")
    @CoreApi(value="clientTask.list", response=ClientTaskModels.Page.class, published=false)
    public AjaxResult list(@RequestParam(defaultValue="1") int pageNum, @RequestParam(defaultValue="20") int pageSize) {
        return success(queries.list(pageNum, pageSize));
    }
    @GetMapping("/tasks/{id}")
    @PreAuthorize("@ss.hasPermi('knowledge:client:query')")
    @CoreApi(value="clientTask.get", response=ClientTaskModels.TaskDetail.class, published=false)
    public AjaxResult get(@PathVariable String id) { return success(queries.detail(id)); }
    @GetMapping("/tasks/{id}/files/{fileId}")
    @PreAuthorize("@ss.hasPermi('knowledge:client:query')")
    @CoreApi(value="clientTask.download", response=byte[].class, shape=CoreApi.Shape.BINARY,
            mediaType="application/octet-stream", published=false)
    public void download(@PathVariable String id, @PathVariable String fileId, HttpServletResponse response) throws Exception {
        var file = queries.file(id, fileId); renders.assertAssetDownload(file.assetId); assets.requireReady(file.assetId);
        response.setContentType("application/octet-stream"); response.setContentLengthLong(file.fileSize);
        response.setHeader("Cache-Control", "private, no-store"); response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("Content-Security-Policy", "sandbox; default-src 'none'");
        FileUtils.setAttachmentResponseHeader(response, file.fileName);
        try (InputStream input = assets.openContent(file.assetId)) { input.transferTo(response.getOutputStream()); }
    }
    @PostMapping("/executions/claim")
    @PreAuthorize("@ss.hasPermi('knowledge:client:execute')")
    @CoreApi(value="clientTask.claim", response=ClientTaskModels.Assignment.class, published=false)
    public AjaxResult claim(@Valid @RequestBody ClientTaskModels.Claim body) { return success(execution.claim(body)); }
    @PostMapping("/executions/{id}/heartbeat")
    @PreAuthorize("@ss.hasPermi('knowledge:client:execute')")
    @CoreApi(value="clientTask.heartbeat", response=ClientTaskModels.Assignment.class, published=false)
    public AjaxResult heartbeat(@PathVariable String id, @Valid @RequestBody ClientTaskModels.Lease body) { return success(execution.heartbeat(id, body)); }
    @PostMapping("/executions/{id}/recover")
    @PreAuthorize("@ss.hasPermi('knowledge:client:execute')")
    @CoreApi(value="clientTask.recover", response=ClientTaskModels.Assignment.class, published=false)
    public AjaxResult recover(@PathVariable String id, @Valid @RequestBody ClientTaskModels.Lease body) { return success(execution.recover(id, body)); }
    @PostMapping("/executions/{id}/events")
    @PreAuthorize("@ss.hasPermi('knowledge:client:execute')")
    @CoreApi(value="clientTask.event", response=ClientTaskModels.EventReceipt.class, published=false)
    public AjaxResult event(@PathVariable String id, @Valid @RequestBody ClientTaskModels.Event body) { return success(execution.event(id, body)); }
}
