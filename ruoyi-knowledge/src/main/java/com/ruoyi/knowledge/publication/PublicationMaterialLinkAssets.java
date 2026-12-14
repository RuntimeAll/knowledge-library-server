package com.ruoyi.knowledge.publication;

import static com.ruoyi.knowledge.publication.PublicationSupport.fail;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.mapper.PublicationMapper;
import com.ruoyi.knowledge.publication.PublicationMaterialLinks.Image;
import com.ruoyi.knowledge.publication.PublicationMaterialLinks.ImageRef;
import com.ruoyi.knowledge.publication.PublicationMaterialLinks.Media;
import com.ruoyi.knowledge.publication.PublicationMaterialLinks.Page;
import com.ruoyi.knowledge.publication.PublicationMaterialLinks.Product;
import com.ruoyi.knowledge.publication.PublicationMaterialLinks.ProductRef;
import com.ruoyi.knowledge.publication.PublicationMaterialLinks.Selection;
import com.ruoyi.knowledge.publication.PublicationModels.ProductFact;
import com.ruoyi.knowledge.storage.IKbAssetService;
import com.ruoyi.knowledge.storage.domain.KbAsset;
import com.ruoyi.knowledge.storage.mapper.KbAssetMapper;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

@Component
public class PublicationMaterialLinkAssets {
    private static final long MAX_FILE_BYTES = 25L * 1024 * 1024;
    private static final long MAX_TOTAL_BYTES = 100L * 1024 * 1024;
    private static final Set<String> IMAGE_TYPES = Set.of("image/jpeg", "image/png", "image/gif", "image/webp");
    private final PublicationMapper publications;
    private final KbAssetMapper assetMapper;
    private final IKbAssetService assets;

    public PublicationMaterialLinkAssets(PublicationMapper publications, KbAssetMapper assetMapper, IKbAssetService assets) {
        this.publications = publications;
        this.assetMapper = assetMapper;
        this.assets = assets;
    }

    Page snapshot(Selection selection) {
        if (blank(selection.title()) || blank(selection.postTitle()) || blank(selection.postBody())
                || selection.products().isEmpty() || selection.products().size() > 20
                || selection.images().isEmpty() || selection.images().size() > 40) {
            throw fail(422, "MATERIAL_LINK_BLOCKED", "须备齐发布标题、正文、1至20份PDF成品及1至40张图片");
        }
        List<Long> ids = selection.products().stream().map(ProductRef::productId).toList();
        Map<Long, ProductFact> facts = productFacts(ids);
        if (facts.size() != ids.size()) { throw unavailableMaterial(); }
        List<Long> assetIds = new ArrayList<>(ids.stream().map(id -> facts.get(id).assetId).toList());
        assetIds.addAll(selection.images().stream().map(ImageRef::assetId).toList());
        if (assetIds.contains(null) || new HashSet<>(assetIds).size() != assetIds.size()) { throw unavailableMaterial(); }
        Map<Long, KbAsset> rows = assetMapper.selectByIds(assetIds).stream()
                .collect(Collectors.toMap(KbAsset::getAssetId, Function.identity()));
        var page = new Page(selection,
                ids.stream().map(id -> product(facts.get(id), rows.get(facts.get(id).assetId))).toList(),
                selection.images().stream().map(i -> new Image(i.caption(), media(rows.get(i.assetId()), false))).toList());
        if (media(page).stream().mapToLong(Media::fileSize).sum() > MAX_TOTAL_BYTES) {
            throw fail(422, "MATERIAL_LINK_BLOCKED", "本资料取用文件总大小不能超过100 MiB");
        }
        PublicationMaterialDelivery.verify(selection, page.products());
        return page;
    }

    /** Probe actual original bytes before issuing, outside the transaction that claims the link. */
    void verifyOriginals(Page page) {
        for (Media item : media(page)) {
            try (InputStream source = assets.openContent(item.assetId())) {
                byte[] buffer = new byte[8192];
                MessageDigest digest = MessageDigest.getInstance("SHA-256");
                byte[] header = source.readNBytes(12);
                if (!matchesType(item.mimeType(), header)) { throw changed(); }
                digest.update(header);
                int count;
                long size = header.length;
                while ((count = source.read(buffer)) != -1) {
                    size += count;
                    if (size > item.fileSize()) { throw changed(); }
                    digest.update(buffer, 0, count);
                }
                if (size != item.fileSize() || !item.sha256().equals(HexFormat.of().formatHex(digest.digest()))) {
                    throw changed();
                }
            } catch (IOException | ServiceException e) {
                throw fail(503, "MATERIAL_LINK_READ_FAILED", "成品原件暂无法完整读取，请按原编号重试");
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    void requireCurrent(Page released, Selection current) {
        try {
            if (!sameMaterial(released, snapshot(current))) { throw changed(); }
        } catch (PublicationException e) {
            if (e.getCode() != 422) { throw e; }
            throw changed();
        }
    }

    /** Published bytes and their presentation are stable across catalogue-only product edits. */
    static boolean sameMaterial(Page released, Page current) {
        if (!Objects.equals(released.selection(), current.selection())
                || !Objects.equals(released.images(), current.images())
                || released.products() == null || released.products().size() != current.products().size()) {
            return false;
        }
        for (int i = 0; i < released.products().size(); i++) {
            if (!sameProduct(released.products().get(i), current.products().get(i))) {
                return false;
            }
        }
        return true;
    }

    private static boolean sameProduct(Product released, Product current) {
        return released != null && Objects.equals(released.productId(), current.productId())
                && Objects.equals(released.title(), current.title())
                && Objects.equals(released.media(), current.media());
    }

    KbAsset requireAsset(Page page, Long assetId, boolean downloadsEnabled) {
        var product = page.products().stream().filter(p -> p.media().assetId().equals(assetId)).findFirst();
        var image = page.images().stream().filter(i -> i.media().assetId().equals(assetId)).findFirst();
        if (product.isEmpty() && image.isEmpty()) { throw missing(); }
        if (product.isPresent() && !downloadsEnabled) { throw missing(); }
        KbAsset current = assetMapper.selectById(assetId);
        try {
            if (product.isPresent()) {
                Product claimed = product.get();
                var fact = productFacts(List.of(claimed.productId())).get(claimed.productId());
                if (!sameProduct(claimed, product(fact, current))) { throw missing(); }
            } else if (!Objects.equals(image.orElseThrow().media(), media(current, false))) { throw missing(); }
            return current;
        } catch (PublicationException e) {
            throw missing();
        }
    }

    private Map<Long, ProductFact> productFacts(List<Long> ids) {
        return publications.productFacts(ids).stream().collect(Collectors.toMap(p -> p.id, Function.identity()));
    }

    private static List<Media> media(Page page) {
        return java.util.stream.Stream.concat(page.products().stream().map(Product::media),
                page.images().stream().map(Image::media)).toList();
    }

    private static Product product(ProductFact fact, KbAsset row) {
        if (fact == null || row == null || !Objects.equals(fact.assetId, row.getAssetId())
                || !Objects.equals(fact.sha256, row.getSha256()) || fact.rowVersion == null
                || blank(fact.title)) { throw unavailableMaterial(); }
        return new Product(fact.id, fact.rowVersion, fact.title, media(row, true));
    }

    private static Media media(KbAsset row, boolean pdf) {
        if (row == null || !"READY".equals(row.getStatus()) || !"PRODUCT_ORIGINAL".equals(row.getPurpose())
                || row.getContentType() == null
                || (pdf ? !"application/pdf".equals(row.getContentType()) : !IMAGE_TYPES.contains(row.getContentType()))
                || row.getFileSize() == null || row.getFileSize() <= 0 || row.getFileSize() > MAX_FILE_BYTES
                || row.getSha256() == null || !row.getSha256().matches("[a-f0-9]{64}")
                || blank(row.getOriginalName()) || blank(row.getBucketName()) || blank(row.getObjectKey())) {
            throw unavailableMaterial();
        }
        var binding = PublicationSupport.digest(String.join("\n", row.getBucketName(), row.getObjectKey(),
                Objects.toString(row.getOssVersionId(), ""), Objects.toString(row.getStorageProvider(), "")));
        return new Media(row.getAssetId(), row.getOriginalName(), row.getContentType(), row.getFileSize(), row.getSha256(), binding);
    }

    private static boolean matchesType(String mimeType, byte[] bytes) {
        if (bytes.length < 12) { return false; }
        return switch (mimeType) {
            case "application/pdf" -> header(bytes, 0, "%PDF-");
            case "image/jpeg" -> bytes[0] == (byte) 0xff && bytes[1] == (byte) 0xd8 && bytes[2] == (byte) 0xff;
            case "image/png" -> bytes[0] == (byte) 0x89 && header(bytes, 1, "PNG\r\n\u001a\n");
            case "image/gif" -> header(bytes, 0, "GIF87a") || header(bytes, 0, "GIF89a");
            case "image/webp" -> header(bytes, 0, "RIFF") && header(bytes, 8, "WEBP");
            default -> false;
        };
    }

    private static boolean header(byte[] bytes, int offset, String prefix) {
        for (int i = 0; i < prefix.length(); i++) {
            if (bytes[offset + i] != (byte) prefix.charAt(i)) { return false; }
        }
        return true;
    }

    private static boolean blank(String value) { return value == null || value.isBlank(); }
    private static PublicationException unavailableMaterial() {
        return fail(422, "MATERIAL_LINK_BLOCKED", "只支持已归档的可取用PDF原件及指定格式的配图");
    }
    static PublicationException changed() { return fail(409, "MATERIAL_LINK_CHANGED", "取用资料已变化，请重新核实"); }
    static PublicationException missing() { return fail(404, "SHARE_UNAVAILABLE", "该分享资料不可用"); }
}
