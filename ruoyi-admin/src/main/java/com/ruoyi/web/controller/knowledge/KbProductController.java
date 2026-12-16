package com.ruoyi.web.controller.knowledge;

import com.ruoyi.common.annotation.Log;
import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.core.page.TableDataInfo;
import com.ruoyi.common.enums.BusinessType;
import com.ruoyi.knowledge.domain.KbProduct;
import com.ruoyi.knowledge.service.IKbProductService;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 成品库的管理接口。正文导入和文件流量使用独立接口。 */
@RestController
@RequestMapping("/knowledge/product")
public class KbProductController extends BaseController {
    private final IKbProductService service;

    public KbProductController(IKbProductService service) {
        this.service = service;
    }

    @PreAuthorize("@ss.hasPermi('knowledge:product:list')")
    @GetMapping("/list")
    @com.ruoyi.web.core.docs.CoreApi(value = "product.list", response = com.ruoyi.knowledge.domain.KbProduct.class, shape = com.ruoyi.web.core.docs.CoreApi.Shape.PAGE, queryFields = {"title", "subject", "resourceType", "catalogStatus", "sourceKind", "extractionStatus", "authenticityStatus", "chapterMatch", "textbookVersion", "grade", "term", "yearField", "regionRole", "regionCode", "coverageMode", "examPurpose", "organizerLevel", "paperNature", "audienceRole", "provenanceStatus", "historyMode", "outlineId", "outlineNodeId", "kpId", "rootProductId", "materialId", "yearFrom", "yearTo", "examYear", "academicYearStart", "regionDescendants", "includeNationwide"})
    public TableDataInfo list(
            com.ruoyi.knowledge.catalog.KbCatalogQuery query,
            jakarta.servlet.http.HttpServletRequest request) {
        query.rejectUnknown(request.getParameterMap().keySet());
        service.prepareQuery(query);
        startPage();
        return getDataTable(service.list(query));
    }

    @PreAuthorize("@ss.hasPermi('knowledge:product:query')")
    @GetMapping("/{id}")
    @com.ruoyi.web.core.docs.CoreApi(value = "product.get", response = com.ruoyi.knowledge.domain.KbProduct.class)
    public AjaxResult get(@PathVariable Long id) {
        return success(service.get(id));
    }

    @PreAuthorize("@ss.hasPermi('knowledge:product:add')")
    @Log(title = "成品库", businessType = BusinessType.INSERT)
    @PostMapping
    @com.ruoyi.web.core.docs.CoreApi(value = "product.create", response = com.ruoyi.knowledge.domain.KbProduct.class, published = false)
    public AjaxResult create(@RequestBody KbProduct data) {
        data.setCreateBy(getUsername());
        return success(service.create(data));
    }

    @PreAuthorize("@ss.hasPermi('knowledge:product:edit')")
    @Log(title = "成品库", businessType = BusinessType.UPDATE)
    @PutMapping
    @com.ruoyi.web.core.docs.CoreApi(value = "product.update", response = com.ruoyi.knowledge.domain.KbProduct.class, published = false)
    public AjaxResult update(@RequestBody KbProduct data) {
        data.setUpdateBy(getUsername());
        return success(service.update(data));
    }

    @PreAuthorize("@ss.hasPermi('knowledge:product:remove')")
    @Log(title = "成品库", businessType = BusinessType.DELETE)
    @DeleteMapping("/{ids}")
    @com.ruoyi.web.core.docs.CoreApi(value = "product.delete", response = Void.class, published = false)
    public AjaxResult delete(@PathVariable Long[] ids) {
        service.delete(ids);
        return success();
    }

    @PreAuthorize("@ss.hasPermi('knowledge:product:remove')")
    @Log(title = "移除成品", businessType = BusinessType.DELETE)
    @DeleteMapping("/{id}/from-library")
    @com.ruoyi.web.core.docs.CoreApi(value = "product.removeFromLibrary", response = IKbProductService.Removal.class,
            published = false, queryFields = {"rowVersion"})
    public AjaxResult removeFromLibrary(@PathVariable Long id, @RequestParam Long rowVersion) {
        return success(service.removeFromLibrary(id, rowVersion, getUsername()));
    }

    @PreAuthorize("@ss.hasPermi('knowledge:product:query')")
    @GetMapping("/{id}/versions")
    @com.ruoyi.web.core.docs.CoreApi(value = "product.versions", response = com.ruoyi.knowledge.domain.KbProduct.class, published = false, shape = com.ruoyi.web.core.docs.CoreApi.Shape.ARRAY)
    public AjaxResult versions(@PathVariable Long id) {
        return success(service.versions(id));
    }

    @PreAuthorize("@ss.hasPermi('knowledge:product:edit')")
    @Log(title = "资料描述", businessType = BusinessType.UPDATE)
    @PutMapping("/{id}/catalog")
    @com.ruoyi.web.core.docs.CoreApi(value = "product.updateCatalog", response = com.ruoyi.knowledge.domain.KbProduct.class, published = false)
    public AjaxResult catalog(
            @PathVariable Long id,
            @RequestBody com.ruoyi.knowledge.catalog.KbCatalogCommand command) {
        return success(service.catalog(id, command, getUsername()));
    }
}
