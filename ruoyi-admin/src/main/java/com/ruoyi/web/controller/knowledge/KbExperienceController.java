package com.ruoyi.web.controller.knowledge;

import com.ruoyi.common.annotation.Log;
import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.core.page.TableDataInfo;
import com.ruoyi.common.enums.BusinessType;
import com.ruoyi.common.utils.SecurityUtils;
import com.ruoyi.knowledge.layout.*;
import com.ruoyi.web.core.docs.CoreApi;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/knowledge")
public class KbExperienceController extends BaseController {
    private final IKbExperienceService service;
    private final KbTemplateArchivePreviewService archivedSamples;

    public KbExperienceController(IKbExperienceService service, KbTemplateArchivePreviewService archivedSamples) {
        this.service = service;
        this.archivedSamples = archivedSamples;
    }

    @GetMapping("/experiences")
    @PreAuthorize("@ss.hasPermi('knowledge:experience:list')")
    @CoreApi(value="experience.list", response=KbExperience.class, shape=CoreApi.Shape.PAGE, queryFields={"name", "status"}, published=false)
    public TableDataInfo list(KbExperience query) {
        startPage();
        return getDataTable(service.list(query));
    }

    @GetMapping("/experiences/{id}")
    @PreAuthorize("@ss.hasPermi('knowledge:experience:query')")
    @CoreApi(value="experience.get", response=KbExperience.class, published=false)
    public AjaxResult get(@PathVariable Long id) {
        return success(service.get(id));
    }

    @GetMapping("/experiences/{id}/archived-sample")
    @PreAuthorize("@ss.hasPermi('knowledge:experience:query') and @ss.hasPermi('knowledge:product:query') and @ss.hasPermi('knowledge:asset:download')")
    @CoreApi(value="experience.archivedSample", response=KbTemplateArchivePreviewService.File.class,
            published=false, queryFields={"templateVersionId", "productId"})
    public AjaxResult archivedSample(@PathVariable Long id, @RequestParam(required = false) Long templateVersionId,
            @RequestParam(required = false) Long productId) {
        return success(archivedSamples.find(id, templateVersionId, productId));
    }

    @PostMapping("/experiences")
    @PreAuthorize("@ss.hasPermi('knowledge:experience:add')")
    @Log(title = "资料模板", businessType = BusinessType.INSERT)
    @CoreApi(value="experience.create", response=KbExperience.class, published=false)
    public AjaxResult create(@RequestBody KbExperience data) {
        return success(service.create(data));
    }

    @PutMapping("/experiences")
    @PreAuthorize("@ss.hasPermi('knowledge:experience:edit')")
    @Log(title = "资料模板", businessType = BusinessType.UPDATE)
    @CoreApi(value="experience.update", response=KbExperience.class, published=false)
    public AjaxResult update(@RequestBody KbExperience data) {
        return success(service.update(data));
    }

    @GetMapping("/experiences/{id}/delete-blockers")
    @PreAuthorize("@ss.hasPermi('knowledge:experience:remove')")
    @CoreApi(value="experience.deleteBlockers", response=KbExperienceDeletionCheck.class, published=false)
    public AjaxResult deleteBlockers(@PathVariable Long id) {
        return success(service.deletionCheck(id));
    }

    @DeleteMapping("/experiences/{ids}")
    @PreAuthorize("@ss.hasPermi('knowledge:experience:remove')")
    @Log(title = "资料模板", businessType = BusinessType.DELETE)
    @CoreApi(value="experience.delete", response=KbExperienceDeletionCheck.Result.class, published=false)
    public AjaxResult delete(@PathVariable Long[] ids) {
        return success(service.delete(ids));
    }

    @GetMapping("/experiences/{id}/versions")
    @PreAuthorize("@ss.hasPermi('knowledge:experience:query')")
    @CoreApi(value="experience.versions", response=KbExperienceVersion.class, shape=CoreApi.Shape.PAGE, published=false)
    public TableDataInfo versions(
            @PathVariable Long id, @RequestParam(required = false) String status) {
        startPage();
        return getDataTable(service.versions(id, status));
    }

    @PostMapping("/experiences/{id}/versions")
    @PreAuthorize("@ss.hasPermi('knowledge:experience:edit')")
    @Log(title = "模板版本", businessType = BusinessType.INSERT)
    @CoreApi(value="experience.versionCreate", response=KbExperienceVersion.class, published=false)
    public AjaxResult createVersion(@PathVariable Long id, @RequestBody KbExperienceVersion data) {
        return success(service.createVersion(id, data));
    }

    @GetMapping("/experience-versions/options")
    @PreAuthorize("@ss.hasAnyPermi('knowledge:experience:query,knowledge:render:add')")
    @CoreApi(value="experience.options", response=KbExperienceVersion.class, shape=CoreApi.Shape.ARRAY, published=false)
    public AjaxResult options(@RequestParam(required = false) String taskType,
            @RequestParam(required = false) String exerciseTypeCode, @RequestParam(required = false) String selectionMode,
            @RequestParam(required = false) String subject, @RequestParam(required = false) String textbookVersion,
            @RequestParam(required = false) String grade, @RequestParam(required = false) String term) {
        if ("LATEST_PER_TEMPLATE".equals(selectionMode)) {
            return success(service.latest(taskType, exerciseTypeCode, subject, textbookVersion, grade, term));
        }
        if (selectionMode != null || subject != null || textbookVersion != null || grade != null || term != null) {
            throw new com.ruoyi.common.exception.ServiceException("按范围筛选须使用最新资料模板模式", 400);
        }
        return success(taskType == null && exerciseTypeCode == null
                ? service.options() : service.options(taskType, exerciseTypeCode));
    }

    @GetMapping("/experience-versions/{id}")
    @PreAuthorize("@ss.hasAnyPermi('knowledge:experience:query,knowledge:render:add')")
    @CoreApi(value="experience.version", response=KbExperienceVersion.class, published=false)
    public AjaxResult version(@PathVariable Long id) {
        var permissions = SecurityUtils.getLoginUser().getPermissions();
        boolean manage =
                SecurityUtils.isAdmin(getUserId())
                        || permissions.contains("*:*:*")
                        || permissions.contains("knowledge:experience:query");
        return success(manage ? service.version(id) : service.usableVersion(id));
    }

    @PutMapping("/experience-versions/{id}")
    @PreAuthorize("@ss.hasPermi('knowledge:experience:edit')")
    @Log(title = "模板版本", businessType = BusinessType.UPDATE)
    @CoreApi(value="experience.versionUpdate", response=KbExperienceVersion.class, published=false)
    public AjaxResult updateVersion(@PathVariable Long id, @RequestBody KbExperienceVersion data) {
        return success(service.updateVersion(id, data));
    }

    public record PublishRequest(Long rowVersion, String expectedDefinitionHash) {}

    @PostMapping("/experience-versions/{id}/publish")
    @PreAuthorize("@ss.hasPermi('knowledge:experience:publish')")
    @Log(title = "模板发布", businessType = BusinessType.UPDATE)
    @CoreApi(value="experience.publish", response=KbExperienceVersion.class, published=false)
    public AjaxResult publish(@PathVariable Long id, @RequestBody PublishRequest request) {
        return success(service.publish(id, request.rowVersion(), getUsername(), request.expectedDefinitionHash()));
    }

    @DeleteMapping("/experience-versions/{id}")
    @PreAuthorize("@ss.hasPermi('knowledge:experience:remove')")
    @Log(title = "模板版本", businessType = BusinessType.DELETE)
    @CoreApi(value="experience.versionDelete", response=Void.class, published=false)
    public AjaxResult deleteVersion(@PathVariable Long id) {
        service.deleteVersion(id);
        return success();
    }
}
