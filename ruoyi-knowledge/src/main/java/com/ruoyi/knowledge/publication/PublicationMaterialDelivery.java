package com.ruoyi.knowledge.publication;

import static com.ruoyi.knowledge.publication.PublicationSupport.fail;
import com.ruoyi.knowledge.mapper.PublicationMapper;
import com.ruoyi.knowledge.publication.PublicationMaterialLinks.BaiduFile;
import com.ruoyi.knowledge.publication.PublicationMaterialLinks.BaiduShare;
import com.ruoyi.knowledge.publication.PublicationMaterialLinks.Product;
import com.ruoyi.knowledge.publication.PublicationMaterialLinks.Selection;
import com.ruoyi.knowledge.publication.PublicationModels.Input;
import com.ruoyi.knowledge.publication.PublicationRows.PublicationProduct;
import java.net.URI;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

final class PublicationMaterialDelivery {
    private PublicationMaterialDelivery() { }

    static List<BaiduShare> read(Long id, PublicationMapper mapper, List<PublicationProduct> products) {
        Map<Long, Long> productIds = new HashMap<>();
        for (PublicationProduct row : products) { productIds.put(row.id, row.productId); }
        var files = mapper.files(id);
        return mapper.shares(id).stream().map(s -> new BaiduShare(s.shareUrl, optionalCode(s.extractionCode),
                s.sortOrder, ordered(files.stream().filter(f -> Objects.equals(f.baiduShareId, s.id)).map(f ->
                new BaiduFile(productIds.get(f.publicationProductId), f.remoteFileId, f.remoteFileName,
                        f.remoteFileSize, verified(f.mappingStatus, f.verificationNote))).toList()))).toList();
    }

    static List<BaiduShare> from(Input input) {
        return input.baiduShares.stream().map(s -> new BaiduShare(s.shareUrl, optionalCode(s.extractionCode),
                s.sortOrder, ordered(s.files.stream().map(f -> new BaiduFile(f.productId, f.remoteFileId, f.remoteFileName,
                        f.remoteFileSize, verified(f.mappingStatus, f.verificationNote))).toList())))
                .sorted(Comparator.comparing(BaiduShare::order)).toList();
    }

    static void verify(Selection selection, List<Product> products) {
        var sizes = products.stream().collect(java.util.stream.Collectors.toMap(Product::productId, p -> p.media().fileSize()));
        Set<Long> mapped = new HashSet<>();
        Set<String> remoteIds = new HashSet<>();
        Set<String> links = new HashSet<>();
        for (BaiduShare share : selection.baidu()) {
            if (share.files().isEmpty() || !safeBaiduUrl(share.url()) || !links.add(share.url())
                    || (share.code() != null && !share.code().matches("[A-Za-z0-9]{4}"))) { throw blocked(); }
            for (BaiduFile file : share.files()) {
                if (!file.verified() || file.productId() == null || file.fileId() == null || !file.fileId().matches("[1-9][0-9]{0,29}")
                        || file.name() == null || file.name().isBlank() || file.size() == null
                        || !Objects.equals(sizes.get(file.productId()), file.size())
                        || !mapped.add(file.productId()) || !remoteIds.add(file.fileId())) { throw blocked(); }
            }
        }
        if (!mapped.equals(sizes.keySet())) { throw blocked(); }
    }

    private static boolean safeBaiduUrl(String url) {
        if (url == null) { return false; }
        try {
            URI uri = URI.create(url);
            return "https".equals(uri.getScheme()) && "pan.baidu.com".equals(uri.getHost())
                    && uri.getPort() == -1 && uri.getUserInfo() == null && uri.getFragment() == null
                    && uri.getRawPath().matches("/s/[A-Za-z0-9_-]{3,128}")
                    && (uri.getRawQuery() == null || uri.getRawQuery().matches("pwd=[A-Za-z0-9]{4}"));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static List<BaiduFile> ordered(List<BaiduFile> values) {
        return values.stream().sorted(Comparator.comparing(BaiduFile::productId, Comparator.nullsFirst(Comparator.naturalOrder()))).toList();
    }

    private static boolean verified(String status, String note) { return "VERIFIED".equals(status) && note != null && !note.isBlank(); }
    private static String optionalCode(String code) { return code == null || code.isBlank() ? null : code; }
    private static PublicationException blocked() {
        return fail(422, "MATERIAL_LINK_BLOCKED", "每份PDF需有已核实的百度网盘文件及同大小的对应原件，分享不能混入未核实文件");
    }
}
