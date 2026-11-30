package com.ruoyi.web.controller.knowledge;

import com.ruoyi.common.annotation.Log;
import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.enums.BusinessType;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.file.FileUtils;
import com.ruoyi.knowledge.productlibrary.ProductLibraryModels;
import com.ruoyi.knowledge.productlibrary.ProductLibraryPointModels;
import com.ruoyi.knowledge.productlibrary.ProductLibraryPointQuery;
import com.ruoyi.knowledge.productlibrary.ProductLibraryPointService;
import com.ruoyi.knowledge.catalog.ProductResourceTypes;
import com.ruoyi.knowledge.productlibrary.ProductLibraryQuery;
import com.ruoyi.knowledge.productlibrary.ProductLibraryQueryService;
import com.ruoyi.knowledge.productlibrary.ProductLibraryWriteService;
import com.ruoyi.knowledge.productlibrary.ProductLibraryRelationService;
import com.ruoyi.knowledge.productlibrary.ProductLibraryReconcileService;
import com.ruoyi.knowledge.storage.IKbAssetService;
import com.ruoyi.knowledge.layout.IKbRenderService;
import com.ruoyi.web.core.docs.CoreApi;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.io.InputStream;
import java.util.Set;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Shared read surface: one main deliverable, with fixed subordinate answers. */
@RestController
@RequestMapping("/knowledge/product-library")
public class KbProductLibraryController extends BaseController {
    private static final Set<String> QUERY_FIELDS = Set.of("pageNum", "pageSize", "title", "subject", "subjects", "resourceType",
            "textbookVersion", "grade", "term", "outlineId", "outlineNodeId", "kpId", "containsRole");
    private final ProductLibraryQueryService queries;
    private final ProductLibraryWriteService writes;
    private final ProductLibraryRelationService relations;
    private final ProductLibraryReconcileService reconcile;
    private final IKbAssetService assets;
    private final ProductLibraryPointService points;
    private final com.ruoyi.knowledge.productlibrary.ProductOriginService origins;
    private final IKbRenderService renders;
    public KbProductLibraryController(ProductLibraryQueryService queries, ProductLibraryWriteService writes,
            ProductLibraryRelationService relations, ProductLibraryReconcileService reconcile,
            IKbAssetService assets, IKbRenderService renders, ProductLibraryPointService points,
            com.ruoyi.knowledge.productlibrary.ProductOriginService origins) {
        this.queries = queries; this.writes = writes; this.relations = relations;
        this.reconcile = reconcile; this.assets = assets; this.renders = renders; this.points = points; this.origins = origins;
    }
    @GetMapping("/options")
    @PreAuthorize("@ss.hasPermi('knowledge:product:list')")
    @CoreApi(value="productLibrary.options", response=ProductResourceTypes.Options.class, published=false)
    public AjaxResult options() { return success(ProductResourceTypes.options()); }
    @GetMapping("/knowledge-points")
    @PreAuthorize("@ss.hasPermi('knowledge:product:list')")
    @CoreApi(value="productLibrary.knowledgePoints", response=ProductLibraryPointModels.Page.class, published=false,
            queryFields={"parentId", "keyword", "subject", "outlineId", "pageNum", "pageSize"})
    public AjaxResult knowledgePoints(ProductLibraryPointQuery query, HttpServletRequest request) {
        if (!Set.of("parentId", "keyword", "subject", "outlineId", "pageNum", "pageSize").containsAll(request.getParameterMap().keySet())) {
            throw new ServiceException("存在未定义查询条件", 400);
        }
        return success(points.list(query));
    }
    @GetMapping("/list")
    @PreAuthorize("@ss.hasPermi('knowledge:product:list')")
    @CoreApi(value="productLibrary.list", response=ProductLibraryModels.Page.class, published=false,
            queryFields={"pageNum", "pageSize", "title", "subject", "subjects", "resourceType", "textbookVersion", "grade", "term", "outlineId", "outlineNodeId", "kpId", "containsRole"})
    public AjaxResult list(ProductLibraryQuery query, HttpServletRequest request) {
        if (!QUERY_FIELDS.containsAll(request.getParameterMap().keySet())) { throw new ServiceException("存在未定义查询条件", 400); }
        return success(queries.list(query));
    }
    @GetMapping("/{id}")
    @PreAuthorize("@ss.hasPermi('knowledge:product:query')")
    @CoreApi(value="productLibrary.get", response=ProductLibraryModels.WorkDetail.class, published=false)
    public AjaxResult get(@PathVariable String id) { return success(queries.detail(id)); }
    @GetMapping("/{id}/versions")
    @PreAuthorize("@ss.hasPermi('knowledge:product:query')")
    @CoreApi(value="productLibrary.versions", response=ProductLibraryModels.VersionPage.class, published=false)
    public AjaxResult versions(@PathVariable String id, @RequestParam(defaultValue="1") int pageNum,
            @RequestParam(defaultValue="20") int pageSize) {
        return success(queries.versions(id, pageNum, pageSize));
    }

    @GetMapping("/{id}/versions/{versionId}/origins")
    @PreAuthorize("@ss.hasPermi('knowledge:product:query') and @ss.hasPermi('knowledge:client:query')")
    @CoreApi(value="productVersion.origins", response=ProductLibraryModels.OriginPage.class, published=false)
    public AjaxResult origins(@PathVariable String id, @PathVariable String versionId,
            @RequestParam(defaultValue="1") int pageNum, @RequestParam(defaultValue="20") int pageSize) {
        return success(origins.list(id, versionId, pageNum, pageSize));
    }

    @GetMapping("/{id}/versions/{versionId}")
    @PreAuthorize("@ss.hasPermi('knowledge:product:query')")
    @CoreApi(value="productLibrary.version", response=ProductLibraryModels.VersionView.class, published=false)
    public AjaxResult version(@PathVariable String id, @PathVariable String versionId) { return success(queries.version(id, versionId)); }
    @GetMapping("/{id}/files/{memberId}")
    @PreAuthorize("@ss.hasPermi('knowledge:product:query') and @ss.hasPermi('knowledge:asset:download')")
    @CoreApi(value="productLibrary.download", response=byte[].class, shape=CoreApi.Shape.BINARY, mediaType="application/octet-stream", published=false)
    public void file(@PathVariable String id, @PathVariable String memberId, HttpServletResponse response) throws Exception {
        var file = queries.file(id, memberId); Long assetId = Long.valueOf(file.assetId());
        renders.assertAssetDownload(assetId); var asset = assets.requireReady(assetId);
        response.setContentType("application/octet-stream"); response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("Content-Security-Policy", "sandbox; default-src 'none'");
        response.setContentLengthLong(asset.getFileSize()); FileUtils.setAttachmentResponseHeader(response, asset.getOriginalName());
        try (InputStream input = assets.openContent(assetId)) { input.transferTo(response.getOutputStream()); }
    }
    @PostMapping("/register")
    @PreAuthorize("@ss.hasPermi('knowledge:product:add') and @ss.hasPermi('knowledge:product:edit')")
    @Log(title="主成品完整配套", businessType=BusinessType.INSERT)
    @CoreApi(value="productLibrary.register", response=ProductLibraryModels.WorkDetail.class, published=false)
    public AjaxResult register(@Valid @RequestBody ProductLibraryModels.Register request) { return success(writes.register(request)); }
    @PostMapping("/{id}/relations")
    @PreAuthorize("@ss.hasPermi('knowledge:product:edit')")
    @Log(title="主成品关联", businessType=BusinessType.INSERT)
    @CoreApi(value="productLibrary.relate", response=ProductLibraryModels.RelationView.class, published=false)
    public AjaxResult relate(@PathVariable String id, @Valid @RequestBody ProductLibraryModels.Relate request) { return success(relations.relate(id, request)); }
    @PostMapping("/reconcile")
    @PreAuthorize("@ss.hasPermi('knowledge:product:edit')")
    @Log(title="主成品兼容登记", businessType=BusinessType.INSERT)
    @CoreApi(value="productLibrary.reconcile", response=ProductLibraryModels.ReconcileResult.class, published=false)
    public AjaxResult reconcile(@Valid @RequestBody ProductLibraryModels.Reconcile request) { return success(reconcile.reconcile(request)); }
}
