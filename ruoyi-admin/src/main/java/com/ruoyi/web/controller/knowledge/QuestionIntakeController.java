package com.ruoyi.web.controller.knowledge;

import com.ruoyi.common.annotation.Anonymous;
import com.ruoyi.common.annotation.Log;
import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.enums.BusinessType;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.SecurityUtils;
import com.ruoyi.knowledge.catalog.KbExamSourcePreflight;
import com.ruoyi.knowledge.importing.QuestionIntakeService;
import com.ruoyi.knowledge.importing.QuestionV2Validator;
import com.ruoyi.knowledge.storage.ObjectStorage;
import com.ruoyi.web.core.docs.CoreApi;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.List;
import java.util.Set;
import org.springframework.context.annotation.Profile;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/knowledge/import/intake")
@Profile({"task-center-local", "knowledge-v2"})
public class QuestionIntakeController extends BaseController {
    private static final String V1 = "question-intake/v1";
    private static final Set<String> TEST_ACCOUNTS = Set.of("admin-test", "admin-test-2");
    private final QuestionIntakeService intake;
    private final ObjectStorage storage;

    public QuestionIntakeController(QuestionIntakeService intake, ObjectStorage storage) {
        this.intake = intake;
        this.storage = storage;
    }

    public record Environment(String mode, String storage, String capability, List<String> capabilities) {}

    @Anonymous
    @GetMapping("/environment")
    @CoreApi(value = "question.intakeEnvironment", response = Environment.class, published = false, anonymous = true)
    public AjaxResult environment() {
        if (!"LOCAL_FS".equals(storage.provider())) {
            throw new ServiceException("开发录题环境信息不存在", 404);
        }
        return success(new Environment("development", "LOCAL_FS", V1, List.of(V1, QuestionV2Validator.SCHEMA)));
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("@ss.hasPermi('knowledge:import:execute')")
    @Log(title = "知识库统一录题", businessType = BusinessType.IMPORT, isSaveRequestData = false, isSaveResponseData = false)
    @CoreApi(value = "question.intake", response = QuestionIntakeService.Receipt.class,
            published = false, streamedJsonRequest = true)
    public AjaxResult submit(HttpServletRequest request,
            @RequestHeader(value = "X-KB-Test-Run", required = false) String testRunId) throws IOException {
        boolean local = requireIntakeAccess();
        if (local && (testRunId == null || testRunId.isBlank())) {
            throw new ServiceException("开发录题必须携带 X-KB-Test-Run", 400);
        }
        if (!local && testRunId != null) {
            throw new ServiceException("正式录题不接受 X-KB-Test-Run", 400);
        }
        byte[] input = request.getInputStream().readNBytes(QuestionIntakeService.MAX_BYTES + 1);
        if (input.length > QuestionIntakeService.MAX_BYTES) throw new ServiceException("录题信封超过 4MiB，请分批", 413);
        return success(intake.submit(input, testRunId));
    }

    @GetMapping("/source/{sourceId}/preflight")
    @PreAuthorize("@ss.hasPermi('knowledge:source:query')")
    @CoreApi(value = "question.intakeSourcePreflight", response = KbExamSourcePreflight.class, published = false)
    public AjaxResult sourcePreflight(@PathVariable Long sourceId) {
        requireIntakeAccess();
        return success(intake.sourcePreflight(sourceId));
    }

    @GetMapping("/{batchId}")
    @PreAuthorize("@ss.hasPermi('knowledge:import:query')")
    @CoreApi(value = "question.getIntake", response = QuestionIntakeService.Receipt.class, published = false)
    public AjaxResult get(@PathVariable Long batchId) {
        requireIntakeAccess();
        return success(intake.get(batchId));
    }

    private boolean requireIntakeAccess() {
        String provider = storage.provider();
        if ("ALIYUN_OSS".equals(provider)) {
            return false;
        }
        if (!"LOCAL_FS".equals(provider)) {
            throw new ServiceException("当前存储未接入统一录题", 503);
        }
        if (!TEST_ACCOUNTS.contains(SecurityUtils.getUsername())) {
            throw new ServiceException("开发录题仅允许 admin-test 或 admin-test-2", 403);
        }
        return true;
    }
}
