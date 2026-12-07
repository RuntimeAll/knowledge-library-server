package com.ruoyi.knowledge.productlibrary;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.productlibrary.mapper.ProductLibraryMapper;
import com.ruoyi.knowledge.storage.IKbAssetService;
import java.io.IOException;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Service;
import org.springframework.util.ConcurrentLruCache;

@Service
public class ProductLibraryCoverService {
    private final ProductLibraryMapper mapper;
    private final IKbAssetService assets;
    private final ProductCoverRasterizer rasterizer;
    private final ProductCoverFiles approvedFiles;
    private final ProductCoverJobs jobs;
    private final Semaphore renderSlots = new Semaphore(2, true);
    private final ConcurrentLruCache<CoverKey, Cover> cache = new ConcurrentLruCache<>(128, this::render);

    public ProductLibraryCoverService(ProductLibraryMapper mapper, IKbAssetService assets,
            ProductCoverRasterizer rasterizer, ProductCoverFiles approvedFiles, ProductCoverJobs jobs) {
        this.mapper = mapper;
        this.assets = assets;
        this.rasterizer = rasterizer;
        this.approvedFiles = approvedFiles;
        this.jobs = jobs;
    }

    public Cover get(String workId, String versionId) {
        // Always enforce current shelf visibility, including when the version's derived image is cached.
        ProductLibraryRows.CoverSource source = mapper.coverSource(workId, versionId);
        if (source == null) {
            throw unavailable();
        }
        String type = ProductCoverRasterizer.mimeType(source.contentType());
        boolean needsDerivedFile = "application/zip".equals(type) || "application/x-zip-compressed".equals(type)
                || ProductCoverProcess.DOCX.equals(type);
        boolean pdf = "application/pdf".equals(type) && ProductCoverRasterizer.supports(type, source.size());
        if (pdf || needsDerivedFile || "text/html".equals(type) || "application/xhtml+xml".equals(type)) {
            byte[] approved = approvedFiles.read(workId, versionId, source.sha256());
            if (approved != null) {
                return withEtag(approved);
            }
            if (!pdf && jobs.pending(workId, versionId, source)) {
                throw new ServiceException("封面正在生成，请稍后重试", 503);
            }
            if (needsDerivedFile) {
                throw unavailable();
            }
        }
        if (!ProductCoverRasterizer.supports(source.contentType(), source.size())) {
            throw unavailable();
        }
        return cache.get(new CoverKey(workId, versionId, source));
    }

    private Cover render(CoverKey key) {
        if (!acquireRenderSlot()) {
            throw new ServiceException("封面生成繁忙，请稍后重试", 503);
        }
        try (var stream = new DigestInputStream(assets.openProductCoverSource(key.source().assetId()), sha256())) {
            byte[] png = rasterizer.render(stream, key.source().contentType(), key.source().size());
            String inputHash = HexFormat.of().formatHex(stream.getMessageDigest().digest());
            if (!inputHash.equalsIgnoreCase(key.source().sha256())) {
                throw unavailable();
            }
            return withEtag(png);
        } catch (IOException failure) {
            throw unavailable();
        } catch (ServiceException failure) {
            Integer code = failure.getCode();
            if (Integer.valueOf(403).equals(code) || Integer.valueOf(404).equals(code)) {
                throw unavailable();
            }
            throw new ServiceException("暂时无法读取封面来源", 503);
        } finally {
            renderSlots.release();
        }
    }

    private boolean acquireRenderSlot() {
        try {
            return renderSlots.tryAcquire(2, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static ServiceException unavailable() {
        return new ServiceException("成品暂无封面", 404);
    }

    private static Cover withEtag(byte[] png) {
        return new Cover(png, HexFormat.of().formatHex(sha256().digest(png)));
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException unsupported) {
            throw new IllegalStateException("SHA-256 unavailable", unsupported);
        }
    }

    private record CoverKey(String workId, String versionId, ProductLibraryRows.CoverSource source) { }

    public record Cover(byte[] png, String etag) { }
}
