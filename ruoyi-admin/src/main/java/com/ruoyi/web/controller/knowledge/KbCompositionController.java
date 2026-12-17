package com.ruoyi.web.controller.knowledge;

import com.ruoyi.common.annotation.Log;
import com.ruoyi.common.constant.HttpStatus;
import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.enums.BusinessType;
import com.ruoyi.knowledge.composition.KbCompositionCatalogService;
import com.ruoyi.knowledge.composition.KbCompositionQuery;
import com.ruoyi.knowledge.composition.KbCompositionPreviewService;
import com.ruoyi.knowledge.composition.KbCompositionService;
import org.springframework.context.annotation.Profile;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/** 组合 v2，沿用题单权限，版本记录只追加。 */
@RestController
@Profile({"task-center-local", "knowledge-v2"})
@RequestMapping("/knowledge/material")
public class KbCompositionController extends BaseController {
    private final KbCompositionService compositions;
    private final KbCompositionCatalogService catalog;

    private final KbCompositionPreviewService previews;

    public KbCompositionController(KbCompositionService compositions, KbCompositionCatalogService catalog,
            KbCompositionPreviewService previews) {
        this.compositions = compositions;
        this.catalog = catalog;
        this.previews = previews;
    }

    @GetMapping("/compositions")
    @PreAuthorize("@ss.hasPermi('knowledge:material:list')")
    @com.ruoyi.web.core.docs.CoreApi(value = "reference.compositionCatalogue", response = KbCompositionQuery.Entry.class,
            shape = com.ruoyi.web.core.docs.CoreApi.Shape.PAGE, published = false,
            queryFields = {"title", "type", "status", "subject", "textbookVersion", "grade", "term",
                    "examYear", "regionCode", "examType", "pageNum", "pageSize"})
    public CataloguePage catalogue(@RequestParam(required = false) String title,
            @RequestParam(required = false) String type, @RequestParam(required = false) String status,
            @RequestParam(required = false) String subject, @RequestParam(required = false) String textbookVersion,
            @RequestParam(required = false) String grade, @RequestParam(required = false) String term,
            @RequestParam(required = false) Integer examYear, @RequestParam(required = false) String regionCode,
            @RequestParam(required = false) String examType,
            @RequestParam(defaultValue = "1") int pageNum, @RequestParam(defaultValue = "20") int pageSize) {
        var filters = new KbCompositionQuery.Filters(title, type, status, subject, textbookVersion, grade, term,
                examYear, regionCode, examType);
        var page = catalog.list(filters, pageNum, pageSize);
        return new CataloguePage(page.rows(), page.total(), HttpStatus.SUCCESS, "查询成功",
                filters.textbookFiltered());
    }

    public record CataloguePage(List<KbCompositionQuery.Entry> rows, long total, int code, String msg,
            boolean textbookFiltersApplied) {
    }

    @GetMapping("/{id}/versions")
    @PreAuthorize("@ss.hasPermi('knowledge:material:query')")
    @com.ruoyi.web.core.docs.CoreApi(value = "reference.compositionVersionList", response = KbCompositionQuery.Version.class,
            shape = com.ruoyi.web.core.docs.CoreApi.Shape.ARRAY, published = false,
            queryFields = {"pageNum", "pageSize"})
    public AjaxResult versions(@PathVariable long id, @RequestParam(defaultValue = "1") int pageNum,
            @RequestParam(defaultValue = "100") int pageSize) {
        var page = catalog.versions(id, pageNum, pageSize);
        return success(page.rows()).put("total", page.total());
    }

    @GetMapping("/{id}/versions/{version}")
    @PreAuthorize("@ss.hasPermi('knowledge:material:query')")
    public AjaxResult version(@PathVariable long id, @PathVariable int version) {
        return success(compositions.version(id, version));
    }

    @GetMapping("/{id}/preview")
    @PreAuthorize("@ss.hasPermi('knowledge:material:query') and "
            + "((@ss.hasPermi('knowledge:render:query') and @ss.hasPermi('knowledge:render:download')) or "
            + "(@ss.hasPermi('knowledge:product:query') and @ss.hasPermi('knowledge:asset:download')))")
    @com.ruoyi.web.core.docs.CoreApi(value = "reference.compositionPreviewFile", response = KbCompositionPreviewService.File.class,
            published = false, queryFields = {"structureVersion", "rowVersion"})
    public AjaxResult preview(@PathVariable long id, @RequestParam(required = false) Integer structureVersion,
            @RequestParam(required = false) Long rowVersion) {
        return success(previews.find(id, structureVersion, rowVersion));
    }

    @DeleteMapping("/compositions/{id}")
    @Log(title = "卷库草稿", businessType = BusinessType.DELETE)
    @PreAuthorize("@ss.hasPermi('knowledge:material:remove')")
    @com.ruoyi.web.core.docs.CoreApi(value = "reference.compositionDeleteDraft", response = Void.class,
            published = false, queryFields = {"expectedStructureVersion"})
    public AjaxResult deleteDraft(@PathVariable long id, @RequestParam int expectedStructureVersion) {
        compositions.deleteDraft(id, expectedStructureVersion);
        return success();
    }

    @PostMapping("/composition-operations")
    @PreAuthorize("#request['operation'] == 'CREATE' ? @ss.hasPermi('knowledge:material:add') : @ss.hasPermi('knowledge:material:edit')")
    public AjaxResult submit(@RequestBody Map<String, Object> request) {
        return success(compositions.submit(request, getUsername()));
    }
}
