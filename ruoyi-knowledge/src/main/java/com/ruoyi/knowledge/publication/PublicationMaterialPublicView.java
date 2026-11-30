package com.ruoyi.knowledge.publication;

import static com.ruoyi.knowledge.publication.PublicationSupport.fail;
import static com.ruoyi.knowledge.publication.PublicationSupport.id;
import com.ruoyi.knowledge.publication.PublicationMaterialLinks.Published;
import com.ruoyi.knowledge.publication.PublicationModels.Materials;
import com.ruoyi.knowledge.publication.PublicationModels.PublicFile;
import com.ruoyi.knowledge.publication.PublicationModels.PublicImage;
import com.ruoyi.knowledge.publication.PublicationModels.PublicProduct;
import com.ruoyi.knowledge.publication.PublicationModels.PublicPublication;
import com.ruoyi.knowledge.publication.PublicationModels.PublicShare;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/** Adapts an authorized material snapshot for the common public publication page. */
final class PublicationMaterialPublicView {
    private PublicationMaterialPublicView() { }

    static PublicPublication view(Published published, String path) {
        var page = published.material();
        var selection = page.selection();
        var products = page.products().stream().map(p -> new PublicProduct(id(p.productId()), p.title(), null,
                id(p.media().assetId()), p.media().originalName(), p.media().mimeType(), assetUrl(path, p.media().assetId()))).toList();
        var shares = selection.baidu().stream().map(s -> new PublicShare(s.url(), s.code(),
                s.files().stream().map(f -> new PublicFile(id(f.productId()), f.name())).toList())).toList();
        return new PublicPublication(null, id(published.contentVersion()), selection.title(), "ON_SALE",
                selection.postTitle(), PublicationCopyText.body(selection.postBody()), selection.listingDescription(), images(published, path),
                products, shares, null, selection.topicKeywords());
    }

    static Materials materials(Published published, String path, String kind, String scope, Long assetId) {
        var version = id(published.contentVersion());
        if ("IMAGES".equals(kind)) {
            if (!("ALL".equals(scope) || ("ONE".equals(scope) && assetId != null))) {
                throw fail(400, "INVALID_REQUEST", "图片范围无效");
            }
            var requested = images(published, path);
            if ("ONE".equals(scope)) {
                requested = requested.stream().filter(image -> Objects.equals(image.assetId(), id(assetId))).toList();
            }
            if (requested.isEmpty()) {
                throw PublicationMaterialLinkAssets.missing();
            }
            return new Materials(kind, version, requested.size(), requested, null);
        }
        if (kind == null) {
            throw fail(400, "INVALID_REQUEST", "文本类别必填");
        }
        var selection = published.material().selection();
        String text = switch (kind) {
            case "TITLE" -> selection.postTitle();
            case "BODY" -> PublicationCopyText.body(selection.postBody());
            case "LISTING_DESCRIPTION" -> selection.listingDescription();
            case "BAIDU" -> selection.baidu().stream().map(s -> PublicationCopyText.baidu(s.url(), s.code(),
                    s.files().stream().map(PublicationMaterialLinks.BaiduFile::name).toList())).collect(Collectors.joining("\n\n"));
            default -> throw fail(400, "INVALID_REQUEST", "文本类别无效");
        };
        return new Materials(kind, version, null, null, text == null ? "" : text);
    }

    private static List<PublicImage> images(Published published, String path) {
        var page = published.material();
        return IntStream.range(0, page.images().size()).mapToObj(i -> {
            var image = page.images().get(i);
            var media = image.media();
            return new PublicImage(id(media.assetId()), page.selection().images().get(i).order(),
                    image.caption(), media.mimeType(), null, null, id(media.fileSize()), assetUrl(path, media.assetId()));
        }).toList();
    }

    private static String assetUrl(String path, Long assetId) { return path + "/assets/" + assetId; }
}
