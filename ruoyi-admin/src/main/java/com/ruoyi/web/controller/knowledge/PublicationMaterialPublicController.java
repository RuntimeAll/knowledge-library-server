package com.ruoyi.web.controller.knowledge;

import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.utils.file.FileUtils;
import com.ruoyi.knowledge.publication.PublicationException;
import com.ruoyi.knowledge.publication.PublicationModels.Materials;
import com.ruoyi.knowledge.publication.PublicationModels.PublicPublication;
import com.ruoyi.web.core.config.PublicationPageShell;
import com.ruoyi.knowledge.publication.PublicationMaterialLinkService;
import com.ruoyi.knowledge.storage.IKbAssetService;
import com.ruoyi.web.core.docs.CoreApi;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/public/publications/material-links/{id}/{operationId}/{token}")
public class PublicationMaterialPublicController {
    private final PublicationMaterialLinkService links;
    private final IKbAssetService assets;

    private final PublicationPageShell pageShell;

    public PublicationMaterialPublicController(PublicationMaterialLinkService links, IKbAssetService assets,
            PublicationPageShell pageShell) {
        this.links = links;
        this.assets = assets;
        this.pageShell = pageShell;
    }

    @GetMapping
    @CoreApi(value = "publication.publicMaterialLinkPage", published = false, anonymous = true, response = byte[].class,
            shape = CoreApi.Shape.BINARY, mediaType = "text/html")
    public void page(@PathVariable Long id, @PathVariable Long operationId, @PathVariable String token,
            HttpServletResponse response) throws Exception {
        links.page(id, operationId, token);
        byte[] bytes = pageShell.read();
        if (bytes == null) {
            throw new PublicationException(503, "DEPENDENCY_UNAVAILABLE", "发布台页面暂不可用，请稍后重试");
        }
        headers(response);
        response.setHeader("Content-Security-Policy",
                "default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' blob: https://*.aliyuncs.com; connect-src 'self'; object-src 'none'; base-uri 'none'; frame-ancestors 'none'");
        response.setContentType("text/html;charset=UTF-8");
        response.setContentLength(bytes.length);
        response.getOutputStream().write(bytes);
    }

    @GetMapping("/view")
    @CoreApi(value = "publication.publicMaterialLinkView", published = false, anonymous = true, response = PublicPublication.class)
    public AjaxResult view(@PathVariable Long id, @PathVariable Long operationId, @PathVariable String token,
            HttpServletResponse response) {
        headers(response);
        return AjaxResult.success(links.view(id, operationId, token));
    }

    @GetMapping("/materials")
    @CoreApi(value = "publication.publicMaterialLinkMaterials", published = false, anonymous = true, response = Materials.class,
            queryFields = {"kind", "scope", "assetId"})
    public AjaxResult materials(@PathVariable Long id, @PathVariable Long operationId, @PathVariable String token,
            @RequestParam String kind, @RequestParam(required = false) String scope,
            @RequestParam(required = false) Long assetId, HttpServletResponse response) {
        headers(response);
        return AjaxResult.success(links.materials(id, operationId, token, kind, scope, assetId));
    }

    @GetMapping("/assets/{assetId}")
    @CoreApi(value = "publication.publicMaterialLinkAsset", published = false, anonymous = true, response = byte[].class,
            shape = CoreApi.Shape.BINARY, mediaType = "application/octet-stream")
    public void asset(@PathVariable Long id, @PathVariable Long operationId, @PathVariable String token,
            @PathVariable Long assetId, HttpServletResponse response) throws Exception {
        var asset = links.asset(id, operationId, token, assetId);
        try (var input = assets.openContent(assetId)) {
            headers(response);
            response.setHeader("Content-Security-Policy", "sandbox; default-src 'none'");
            if ("application/pdf".equals(asset.getContentType())) {
                FileUtils.setAttachmentResponseHeader(response, asset.getOriginalName());
            }
            response.setContentType(asset.getContentType());
            response.setContentLengthLong(asset.getFileSize());
            input.transferTo(response.getOutputStream());
        }
    }

    private static void headers(HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("Referrer-Policy", "no-referrer");
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("X-Robots-Tag", "noindex, nofollow, noarchive");
    }
}
