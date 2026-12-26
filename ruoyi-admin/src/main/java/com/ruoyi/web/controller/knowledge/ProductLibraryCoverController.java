package com.ruoyi.web.controller.knowledge;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.productlibrary.ProductLibraryCoverService;
import com.ruoyi.web.core.docs.CoreApi;
import jakarta.servlet.http.HttpServletRequest;
import java.util.regex.Pattern;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class ProductLibraryCoverController {
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private final ProductLibraryCoverService covers;

    public ProductLibraryCoverController(ProductLibraryCoverService covers) {
        this.covers = covers;
    }

    @GetMapping("/knowledge/product-library/{id}/versions/{versionId}/cover")
    @PreAuthorize("@ss.hasPermi('knowledge:product:list')")
    @CoreApi(value="productLibrary.cover", response=byte[].class, shape=CoreApi.Shape.BINARY,
            mediaType=MediaType.IMAGE_PNG_VALUE, published=false, queryFields={"size"})
    public ResponseEntity<byte[]> cover(@PathVariable String id, @PathVariable String versionId,
            HttpServletRequest request) {
        var params = request.getParameterMap();
        String size = request.getParameter("size");
        boolean sized = params.size() == 1 && params.containsKey("size") && params.get("size").length == 1
                && ("thumb".equals(size) || "preview".equals(size));
        if ((!params.isEmpty() && !sized) || !ID.matcher(id).matches() || !ID.matcher(versionId).matches()) {
            return unavailable(400);
        }
        try {
            var cover = sized ? covers.getSized(id, versionId, "thumb".equals(size)) : covers.get(id, versionId);
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noCache().cachePrivate().mustRevalidate())
                    .contentType(MediaType.IMAGE_PNG)
                    .header("X-Content-Type-Options", "nosniff")
                    .header("X-Cover-Source", cover.oss() ? "oss" : "renderer")
                    .eTag(cover.etag())
                    .body(cover.png());
        } catch (ServiceException failure) {
            if (Integer.valueOf(404).equals(failure.getCode())) {
                return unavailable(404);
            }
            if (Integer.valueOf(503).equals(failure.getCode())) {
                return unavailable(503);
            }
            throw failure;
        }
    }

    private static ResponseEntity<byte[]> unavailable(int status) {
        var response = ResponseEntity.status(status).cacheControl(CacheControl.noStore());
        if (status == 503) {
            response.header(HttpHeaders.RETRY_AFTER, "2");
        }
        return response.build();
    }
}
