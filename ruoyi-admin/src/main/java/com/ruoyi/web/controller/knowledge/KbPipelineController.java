package com.ruoyi.web.controller.knowledge;

import com.ruoyi.common.annotation.Log;
import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.enums.BusinessType;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.pipeline.KbPipelineService;
import com.ruoyi.knowledge.pipeline.PipelineModels;
import com.ruoyi.web.core.docs.CoreApi;
import jakarta.validation.Valid;
import org.springframework.core.env.Environment;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Knowledge-side task ingress; workers only make authenticated outbound requests. */
@RestController
@RequestMapping("/knowledge/pipeline")
public class KbPipelineController extends BaseController {
    private final KbPipelineService service;
    private final boolean retiredOnDevelopment;

    public KbPipelineController(KbPipelineService service, Environment environment) {
        this.service = service;
        this.retiredOnDevelopment = environment.matchesProfiles("task-center-local");
    }

    private void requireLegacyOperations() {
        if (retiredOnDevelopment) {
            throw new ServiceException("制作任务在本机开发版已下线，请使用现行制作入口", 410);
        }
    }
    @PostMapping("/jobs")
    @PreAuthorize("@ss.hasPermi('knowledge:question:add')")
    @Log(title="提交制作任务", businessType=BusinessType.INSERT)
    @CoreApi(value="pipeline.submit", response=PipelineModels.View.class, published=false)
    public AjaxResult submit(@Valid @RequestBody PipelineModels.Submission body) {
        requireLegacyOperations();
        return success(service.submit(body));
    }
    @GetMapping("/jobs")
    @PreAuthorize("@ss.hasPermi('knowledge:question:query')")
    @CoreApi(value="pipeline.list", response=PipelineModels.Page.class, published=false)
    public AjaxResult list(@RequestParam(defaultValue="1") int pageNum, @RequestParam(defaultValue="20") int pageSize) {
        requireLegacyOperations();
        return success(service.list(pageNum, pageSize));
    }
    @GetMapping("/jobs/{runId}")
    @PreAuthorize("@ss.hasPermi('knowledge:question:query')")
    @CoreApi(value="pipeline.get", response=PipelineModels.View.class, published=false)
    public AjaxResult get(@PathVariable String runId) { return success(service.get(runId)); }
    @PostMapping("/jobs/{runId}/control")
    @PreAuthorize("@ss.hasPermi('knowledge:question:edit')")
    @Log(title="控制制作任务", businessType=BusinessType.UPDATE)
    @CoreApi(value="pipeline.control", response=PipelineModels.View.class, published=false)
    public AjaxResult control(@PathVariable String runId, @Valid @RequestBody PipelineModels.Control body) {
        requireLegacyOperations();
        return success(service.control(runId, body));
    }
    @GetMapping("/jobs/{runId}/evidence/{artifactId}")
    @PreAuthorize("@ss.hasPermi('knowledge:question:query')")
    @CoreApi(value="pipeline.evidence", response=byte[].class, shape=CoreApi.Shape.BINARY,
            mediaType="application/octet-stream", published=false)
    public org.springframework.http.ResponseEntity<byte[]> evidence(@PathVariable String runId, @PathVariable String artifactId) {
        var image = service.evidence(runId, artifactId);
        return org.springframework.http.ResponseEntity.ok().contentType(org.springframework.http.MediaType.parseMediaType(image.mediaType()))
                .header("Cache-Control", "private, no-store").header("X-Content-Type-Options", "nosniff").body(image.bytes());
    }
    @PostMapping("/claim")
    @PreAuthorize("@ss.hasPermi('knowledge:question:add')")
    @CoreApi(value="pipeline.claim", response=PipelineModels.Assignment.class, published=false)
    public AjaxResult claim(@Valid @RequestBody PipelineModels.Claim body) {
        requireLegacyOperations();
        return success(service.claim(body));
    }
    @PostMapping("/jobs/{runId}/heartbeat")
    @PreAuthorize("@ss.hasPermi('knowledge:question:add')")
    @CoreApi(value="pipeline.heartbeat", response=PipelineModels.View.class, published=false)
    public AjaxResult heartbeat(@PathVariable String runId, @Valid @RequestBody PipelineModels.Lease body) {
        requireLegacyOperations();
        return success(service.heartbeat(runId, body));
    }
    @PostMapping("/jobs/{runId}/progress")
    @PreAuthorize("@ss.hasPermi('knowledge:question:add')")
    @CoreApi(value="pipeline.progress", response=PipelineModels.View.class, published=false)
    public AjaxResult progress(@PathVariable String runId, @Valid @RequestBody PipelineModels.Progress body) {
        requireLegacyOperations();
        return success(service.progress(runId, body));
    }
    @PostMapping("/jobs/{runId}/candidates")
    @PreAuthorize("@ss.hasPermi('knowledge:question:add')")
    @CoreApi(value="pipeline.uploadCandidate", response=PipelineModels.View.class, published=false)
    public AjaxResult candidate(@PathVariable String runId, @Valid @RequestBody PipelineModels.CandidateUpload body) {
        requireLegacyOperations();
        return success(service.upload(runId, body));
    }
}
