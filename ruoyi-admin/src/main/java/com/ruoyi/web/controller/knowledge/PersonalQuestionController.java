package com.ruoyi.web.controller.knowledge;

import com.ruoyi.common.annotation.Log;
import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.enums.BusinessType;
import com.ruoyi.common.utils.file.FileUtils;
import com.ruoyi.knowledge.layout.IKbRenderService;
import com.ruoyi.knowledge.personalquestion.PersonalQuestionModels.Copy;
import com.ruoyi.knowledge.personalquestion.PersonalQuestionModels.Edit;
import com.ruoyi.knowledge.personalquestion.PersonalQuestionModels.Favorite;
import com.ruoyi.knowledge.personalquestion.PersonalQuestionModels.Intake;
import com.ruoyi.knowledge.personalquestion.PersonalQuestionModels.Page;
import com.ruoyi.knowledge.personalquestion.PersonalQuestionService;
import com.ruoyi.knowledge.storage.IKbAssetService;
import com.ruoyi.knowledge.storage.domain.KbAsset;
import com.ruoyi.web.core.docs.CoreApi;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.io.InputStream;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PatchMapping;
import com.ruoyi.knowledge.personalquestion.PersonalQuestionModels.RelationshipEdit;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestController
@RequestMapping("/knowledge/personal-question")
@PreAuthorize("@ss.hasPermi('knowledge:question:list') and @ss.hasPermi('knowledge:question:query')")
public class PersonalQuestionController extends BaseController {
    private final PersonalQuestionService service;
    private final IKbAssetService assets;
    private final IKbRenderService renders;

    public PersonalQuestionController(PersonalQuestionService service, IKbAssetService assets, IKbRenderService renders) {
        this.service = service;
        this.assets = assets;
        this.renders = renders;
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentNotValidException.class,
            MethodArgumentTypeMismatchException.class})
    public AjaxResult malformedRequest() {
        return AjaxResult.error(400, "个人题库请求格式无效");
    }

    @GetMapping("/list")
    @CoreApi(value = "personalQuestion.list", response = Copy.class, published = false, shape = CoreApi.Shape.PAGE,
            queryFields = {"pageNum", "pageSize", "q", "subject", "questionType", "relationshipIssue"})
    public Page<Copy> list(@RequestParam(defaultValue = "1") int pageNum,
            @RequestParam(defaultValue = "20") int pageSize, @RequestParam(required = false) String q,
            @RequestParam(required = false) String subject, @RequestParam(required = false) String questionType,
            @RequestParam(required = false) String relationshipIssue) {
        return service.list(pageNum, pageSize, q, subject, questionType, relationshipIssue);
    }

    @GetMapping("/by-ids")
    @CoreApi(value = "personalQuestion.byIds", response = Copy.class, published = false, shape = CoreApi.Shape.ARRAY)
    public AjaxResult byIds(@RequestParam(required = false) String ids) {
        return success(service.byIds(ids));
    }

    @GetMapping("/{copyId}")
    @CoreApi(value = "personalQuestion.get", response = Copy.class, published = false)
    public AjaxResult get(@PathVariable long copyId) {
        return success(service.get(copyId));
    }

    @PostMapping("/intake")
    @Log(title = "个人题库直录", businessType = BusinessType.INSERT, isSaveRequestData = false,
            isSaveResponseData = false)
    @CoreApi(value = "personalQuestion.intake", response = Copy.class, published = false)
    public AjaxResult intake(@Valid @RequestBody Intake request) {
        return success(service.intake(request));
    }

    @GetMapping("/intake")
    @CoreApi(value = "personalQuestion.intakeByKey", response = Copy.class, published = false)
    public AjaxResult intakeByKey(@RequestParam String sourceKey) {
        return success(service.intakeByKey(sourceKey));
    }

    @GetMapping("/intake/originals")
    @CoreApi(value = "personalQuestion.originals", response = Copy.class, published = false, shape = CoreApi.Shape.ARRAY,
            queryFields = {"sourceDigest"})
    public AjaxResult originals(@RequestParam String sourceDigest) {
        return success(service.originals(sourceDigest));
    }

    @PostMapping("/intake/merge")
    @Log(title = "归并本人解题记录", businessType = BusinessType.UPDATE, isSaveRequestData = false,
            isSaveResponseData = false)
    @CoreApi(value = "personalQuestion.merge", response = Copy.class, published = false,
            queryFields = {"originalKey", "solvedKey"})
    public AjaxResult merge(@RequestParam String originalKey, @RequestParam String solvedKey) {
        return success(service.mergeIntakes(originalKey, solvedKey));
    }

    @PostMapping("/copy/{publicId}")
    @Log(title = "创建个人题目副本", businessType = BusinessType.INSERT, isSaveRequestData = false,
            isSaveResponseData = false)
    @CoreApi(value = "personalQuestion.copy", response = Copy.class, published = false)
    public AjaxResult copy(@PathVariable long publicId) {
        return success(service.createCopy(publicId));
    }

    @PutMapping("/{copyId}")
    @Log(title = "更新个人题目副本", businessType = BusinessType.UPDATE, isSaveRequestData = false,
            isSaveResponseData = false)
    @CoreApi(value = "personalQuestion.update", response = Copy.class, published = false)
    public AjaxResult update(@PathVariable long copyId, @Valid @RequestBody Edit edit) {
        return success(service.updateCopy(copyId, edit));
    }

    @PatchMapping("/{copyId}")
    @Log(title = "修订个人题目考点与章节", businessType = BusinessType.UPDATE, isSaveRequestData = false,
            isSaveResponseData = false)
    @CoreApi(value = "personalQuestion.reviseRelationships", response = Copy.class, published = false)
    public AjaxResult reviseRelationships(@PathVariable long copyId, @Valid @RequestBody RelationshipEdit edit) {
        return success(service.reviseRelationships(copyId, edit));
    }

    @DeleteMapping("/{copyId}")
    @Log(title = "移除个人题目副本", businessType = BusinessType.DELETE, isSaveRequestData = false,
            isSaveResponseData = false)
    @CoreApi(value = "personalQuestion.delete", response = Void.class, published = false)
    public AjaxResult delete(@PathVariable long copyId, @RequestParam(required = false) String rowVersion) {
        service.deleteCopy(copyId, rowVersion);
        return success();
    }

    @GetMapping("/{copyId}/assets/{assetId}")
    @PreAuthorize("@ss.hasPermi('knowledge:question:list') and @ss.hasPermi('knowledge:question:query')"
            + " and @ss.hasPermi('knowledge:asset:download')")
    @CoreApi(value = "personalQuestion.asset", response = byte[].class, published = false,
            shape = CoreApi.Shape.BINARY, mediaType = "application/octet-stream")
    public void asset(@PathVariable long copyId, @PathVariable long assetId, HttpServletResponse response) throws Exception {
        service.requireCopyAsset(copyId, assetId);
        renders.assertAssetDownload(assetId);
        KbAsset asset = assets.requireReady(assetId);
        response.setContentType("application/octet-stream");
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("Content-Security-Policy", "sandbox; default-src 'none'");
        FileUtils.setAttachmentResponseHeader(response, asset.getOriginalName());
        response.setContentLengthLong(asset.getFileSize());
        try (InputStream input = assets.openContent(assetId)) {
            input.transferTo(response.getOutputStream());
        }
    }

    @GetMapping("/favorites")
    @CoreApi(value = "personalQuestion.favorites", response = Favorite.class, published = false, shape = CoreApi.Shape.PAGE,
            queryFields = {"pageNum", "pageSize", "q", "subject", "questionType"})
    public Page<Favorite> favorites(@RequestParam(defaultValue = "1") int pageNum,
            @RequestParam(defaultValue = "20") int pageSize, @RequestParam(required = false) String q,
            @RequestParam(required = false) String subject, @RequestParam(required = false) String questionType) {
        return service.favorites(pageNum, pageSize, q, subject, questionType);
    }

    @GetMapping("/favorites/status")
    @CoreApi(value = "personalQuestion.favoriteStatus", response = String.class, published = false,
            shape = CoreApi.Shape.ARRAY)
    public AjaxResult favoriteStatus(@RequestParam(required = false) String ids) {
        return success(service.favoriteStatus(ids));
    }

    @PutMapping("/favorites/{publicId}")
    @CoreApi(value = "personalQuestion.favorite", response = Void.class, published = false)
    public AjaxResult favorite(@PathVariable long publicId) {
        service.favorite(publicId);
        return success();
    }

    @DeleteMapping("/favorites/{publicId}")
    @CoreApi(value = "personalQuestion.unfavorite", response = Void.class, published = false)
    public AjaxResult unfavorite(@PathVariable long publicId) {
        service.unfavorite(publicId);
        return success();
    }
}
