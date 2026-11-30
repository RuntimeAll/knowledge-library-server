package com.ruoyi.knowledge.publication;

import static com.ruoyi.knowledge.publication.PublicationSupport.fail;
import static com.ruoyi.knowledge.publication.PublicationSupport.id;
import com.ruoyi.knowledge.publication.PublicationModels.Input;
import com.ruoyi.knowledge.publication.PublicationModels.ImageInput;
import com.ruoyi.knowledge.publication.PublicationModels.ProductFact;
import com.ruoyi.knowledge.publication.PublicationModels.ReleaseFacts;
import com.ruoyi.knowledge.publication.PublicationModels.ShareInput;
import com.ruoyi.knowledge.publication.PublicationModels.Page;
import com.ruoyi.knowledge.publication.PublicationModels.CheckResult;
import com.ruoyi.knowledge.publication.PublicationModels.QuestionCheck;
import com.ruoyi.knowledge.publication.PublicationModels.SourceEvidence;
import com.ruoyi.knowledge.publication.PublicationModels.Snapshot;
import com.ruoyi.knowledge.publication.PublicationModels.RelationQuery;
import com.ruoyi.knowledge.publication.PublicationModels.Relation;
import com.ruoyi.knowledge.publication.PublicationModels.RelationFile;
import com.ruoyi.knowledge.publication.PublicationModels.OutlineLocation;
import com.ruoyi.knowledge.publication.PublicationModels.RelationLink;
import com.ruoyi.knowledge.publication.PublicationModels.PublicImage;
import com.ruoyi.knowledge.publication.PublicationModels.PublicProduct;
import com.ruoyi.knowledge.publication.PublicationModels.PublicFile;
import com.ruoyi.knowledge.publication.PublicationModels.PublicShare;
import com.ruoyi.knowledge.publication.PublicationModels.PublicPublication;
import com.ruoyi.knowledge.publication.PublicationModels.Materials;
import com.ruoyi.knowledge.publication.PublicationRows.Publication;
import com.ruoyi.knowledge.publication.PublicationRows.PublicationOperation;
import com.ruoyi.knowledge.storage.IKbAssetService;
import com.ruoyi.knowledge.storage.domain.KbAsset;
import com.ruoyi.knowledge.storage.mapper.KbAssetMapper;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.safety.Safelist;
import org.springframework.stereotype.Service;

@Service
public class PublicationPublicService {
    private final PublicationService service;
    private final PublicationReadGate checks;
    private final IKbAssetService assets;
    private final KbAssetMapper assetMapper;
    public PublicationPublicService(PublicationService service, PublicationReadGate checks,
            IKbAssetService assets, KbAssetMapper assetMapper) {
        this.service = service; this.checks = checks; this.assets = assets; this.assetMapper = assetMapper;
    }
    public PublicPublication get(String code) {
        return publicView(requireMaterials(code));
    }
    public Materials materials(String code, String kind, String scope, Long assetId) {
        ReadyMaterials ready = requireMaterials(code);
        MaterialInput input = ready.input();
        if ("IMAGES".equals(kind)) { return imageMaterials(ready, scope, assetId); }
        if (kind == null) { throw fail(400, "INVALID_REQUEST", "文本类别必填"); }
        String text = switch (kind) {
            case "TITLE" -> input.postTitle();
            case "BODY" -> PublicationCopyText.body(input.postBody());
            case "LISTING_DESCRIPTION" -> input.listingDescription();
            case "BAIDU" -> input.baiduShares().stream().map(s -> PublicationCopyText.baidu(s.shareUrl, s.extractionCode,
                    s.files.stream().map(f -> f.remoteFileName).toList())).collect(Collectors.joining("\n\n"));
            default -> throw fail(400, "INVALID_REQUEST", "文本类别无效");
        };
        return new Materials(kind, id(ready.row().contentVersion), null, null, text == null ? "" : text);
    }
    private Materials imageMaterials(ReadyMaterials ready, String scope, Long assetId) {
        if (!("ALL".equals(scope) || ("ONE".equals(scope) && assetId != null))) {
            throw fail(400, "INVALID_REQUEST", "图片范围无效");
        }
        List<ImageInput> images = accessibleImages(ready);
        List<ImageInput> selected = "ALL".equals(scope) ? images
                : images.stream().filter(i -> Objects.equals(i.assetId, assetId)).toList();
        if (selected.isEmpty()) { throw unavailable(); }
        return new Materials("IMAGES", id(ready.row().contentVersion), selected.size(), publicImages(ready.row(), selected), null);
    }
    public Page<Relation> relations(String code, RelationQuery query) {
        return service.support.gated(() -> {
            LivePublication ready = requireLive(releaseRow(code));
            Publication row = ready.row();
            if (query.objectType == null || !List.of("PRODUCT", "QUESTION", "SOURCE", "KP", "OUTLINE").contains(query.objectType)
                    || query.pageNum < 1 || query.pageSize < 1 || query.pageSize > 100 || query.pageNum > 1000000) {
                throw fail(400, "INVALID_REQUEST", "关联范围或分页无效");
            }
            query.publicationId = row.id; query.frozenSourceIds = ready.scope().frozenSourceIds; query.offset = (query.pageNum - 1) * query.pageSize;
            List<Relation> items = service.mapper.relationPage(query);
            if (query.objectId != null && items.isEmpty()) { throw unavailable(); }
            List<Long> pageIds = items.stream().map(i -> i.id).toList(); query.pageIds = pageIds;
            List<RelationFile> files = pageIds.isEmpty() ? List.of() : service.mapper.relationFiles(query);
            List<OutlineLocation> nodes = pageIds.isEmpty() || !List.of("KP", "OUTLINE").contains(query.objectType)
                    ? List.of() : service.mapper.relationNodes(query);
            for (RelationFile file : files) { file.contentUrl = relationAssetUrl(row, file.assetId); }
            List<RelationLink> links = new java.util.ArrayList<>(service.mapper.relationLinks(query));
            for (QuestionCheck item : ready.snapshot().check().items) {
                for (SourceEvidence evidence : item.sourceEvidence) {
                    if ("FROZEN_LINEAGE".equals(evidence.kind) && evidence.sourceId != null) {
                        links.add(new RelationLink("FROZEN_LINEAGE", "QUESTION", id(item.questionId), "SOURCE", id(evidence.sourceId)));
                    }
                }
            }
            Set<Long> hiddenProducts = hiddenProductAssets(ready);
            Set<Long> allowed = service.mapper.allowedAssets(ready.scope()).stream().filter(id -> !hiddenProducts.contains(id))
                    .collect(Collectors.toUnmodifiableSet());
            for (Relation item : items) {
                item.links = links.stream().filter(l -> (l.fromType().equals(item.objectType) && l.fromId().equals(id(item.id)))
                        || (l.toType().equals(item.objectType) && l.toId().equals(id(item.id)))).toList();
                item.relationKinds = item.links.stream().map(RelationLink::type).distinct().toList();
                item.stemHtml = sanitize(item.stemHtml, row, allowed); item.answerHtml = sanitize(item.answerHtml, row, allowed);
                item.files = files.stream().filter(f -> f.objectId.equals(item.id) && f.objectType.equals(item.objectType) && !hiddenProducts.contains(f.assetId)).toList();
                item.nodes = nodes.stream().filter(n -> "KP".equals(item.objectType) ? n.kpId.equals(item.id) : n.outlineId.equals(item.id)).toList();
                item.contentUrl = item.assetId == null || hiddenProducts.contains(item.assetId) ? null : relationAssetUrl(row, item.assetId);
            }
            return new Page<>(items, service.mapper.relationCount(query));
        });
    }
    public KbAsset asset(String code, Long assetId, Long contentVersion) {
        return asset(code, assetId, contentVersion, null);
    }
    public KbAsset asset(String code, Long assetId, Long contentVersion, String scope) {
        if (scope != null) {
            if (!"RELATION".equals(scope)) { throw fail(400, "INVALID_REQUEST", "文件取用范围无效"); }
            return service.support.gated(() -> relationAsset(code, assetId, contentVersion));
        }
        ReadyMaterials ready = requireMaterials(code);
        if (!Objects.equals(ready.row().contentVersion, contentVersion)) { throw unavailable(); }
        boolean image = ready.input().images().stream().anyMatch(i -> Objects.equals(i.assetId, assetId));
        if (service.support.productDownloadsEnabled()) {
            if (!image && !isProductAsset(ready, assetId)) { throw unavailable(); }
        } else if (!image || isProductAsset(ready, assetId)) {
            // The same asset can be linked as both an image and a product. The product privacy switch wins.
            throw unavailable();
        }
        return assets.requireReady(assetId);
    }
    private boolean isProductAsset(ReadyMaterials ready, Long assetId) {
        return productFacts(ready).stream().anyMatch(p -> Objects.equals(p.assetId, assetId));
    }
    private KbAsset relationAsset(String code, Long assetId, Long contentVersion) {
        Publication row = releaseRow(code);
        if (!Objects.equals(row.contentVersion, contentVersion)) { throw unavailable(); }
        LivePublication live = liveSnapshot(row);
        // Reject unrelated ids before any potentially expensive audit of the current relation scope.
        if (!service.mapper.allowedAssets(live.scope()).contains(assetId) || hiddenProductAssets(live).contains(assetId)) {
            throw unavailable();
        }
        requireLive(live);
        return assets.requireReady(assetId);
    }
    public KbAsset page(String code) {
        Publication row = releaseRow(code);
        if (!service.mapper.publicSaleExists(row.id, row.lastSaleOperationId, row.contentVersion)) { throw unavailable(); }
        return readyPage(row.shareAssetId);
    }
    private Publication releaseRow(String code) {
        service.support.enabled();
        if (!service.support.distributionEnabled() || !"PUBLIC_PAGE".equals(service.support.deliveryMode())
                || code == null || !code.matches("[a-f0-9]{32}")) {
            throw unavailable();
        }
        Publication row = service.mapper.byCode(code);
        if (row == null || !"ON_SALE".equals(row.status) || !"READY".equals(row.shareState) || row.deletedAt != null
                || row.contentVersion == null || !Objects.equals(row.contentVersion, row.sharedContentVersion)
                || row.lastSaleOperationId == null || row.shareAssetId == null || !"text/html".equals(row.shareContentType)) {
            throw unavailable();
        }
        return row;
    }
    private ReadyMaterials requireMaterials(String code) {
        Publication row = releaseRow(code);
        MaterialSnapshot snapshot = service.support.decode(service.mapper.publicSaleSnapshot(row.id,
                row.lastSaleOperationId, row.contentVersion), MaterialSnapshot.class);
        if (snapshot == null || snapshot.publication() == null) { throw unavailable(); }
        MaterialInput input = snapshot.publication();
        if (input.images() == null || input.products() == null || input.baiduShares() == null) {
            throw fail(503, "DEPENDENCY_UNAVAILABLE", "发布物料暂不可用，请稍后重试");
        }
        return new ReadyMaterials(row, input, snapshot.releaseFacts());
    }
    private LivePublication requireLive(Publication row) {
        return requireLive(liveSnapshot(row));
    }
    private LivePublication liveSnapshot(Publication row) {
        PublicationOperation sale = service.mapper.getOperation(row.id, row.lastSaleOperationId);
        if (sale == null || !"SUCCEEDED".equals(sale.status) || !"SALE".equals(sale.action)
                || !Objects.equals(row.contentVersion, sale.contentVersion)) { throw unavailable(); }
        Snapshot snapshot = service.support.decode(sale.snapshotJson, Snapshot.class);
        if (snapshot == null || snapshot.publication() == null || snapshot.check() == null) { throw unavailable(); }
        return new LivePublication(row, sale, snapshot);
    }
    private LivePublication requireLive(LivePublication live) {
        try {
            Input currentInput = service.graph.read(live.row());
            CheckResult current = checks.evaluate(live.row(), live.sale(), live.snapshot(), currentInput);
            if (!"PASSED".equals(current.status) || !Objects.equals(current.dependencyHash, live.snapshot().check().dependencyHash)) {
                // Current questions can change. Reject live relations without invalidating the published material.
                throw unavailable();
            }
            return live;
        } catch (PublicationException e) { throw e; }
        catch (RuntimeException e) { throw fail(503, "DEPENDENCY_UNAVAILABLE", "资料暂时无法核对，请稍后重试"); }
    }
    private KbAsset readyPage(Long assetId) {
        if (assetId == null) { throw unavailable(); }
        KbAsset page = assets.requireReady(assetId);
        if (!"text/html".equals(page.getContentType())) { throw unavailable(); }
        return page;
    }
    private List<PublicImage> publicImages(Publication row, List<ImageInput> images) {
        List<Long> imageIds = images.stream().map(i -> i.assetId).toList();
        Map<Long, KbAsset> metadata = imageIds.isEmpty() ? Map.of() : assetMapper.selectByIds(imageIds).stream()
                .collect(Collectors.toMap(KbAsset::getAssetId, Function.identity()));
        List<Long> previewIds = imageIds.stream().filter(id -> {
            KbAsset a = metadata.get(id);
            return a != null && "ALIYUN_OSS".equals(a.getStorageProvider()) && a.getFileSize() != null && a.getFileSize() <= 20L * 1024 * 1024
                    && Set.of("image/png", "image/jpeg", "image/webp", "image/gif").contains(a.getContentType());
        }).toList();
        Map<Long, IKbAssetService.Preview> previews = previewIds.isEmpty() ? Map.of() : assets.publicationImagePreviews(previewIds);
        return images.stream().map(i -> {
            KbAsset a = metadata.get(i.assetId);
            if (a == null || !"READY".equals(a.getStatus())) { throw unavailable(); }
            IKbAssetService.Preview preview = previews.get(i.assetId);
            return new PublicImage(id(i.assetId), i.sortOrder, i.caption, a.getContentType(), null, null, id(a.getFileSize()), assetUrl(row, i.assetId),
                    preview == null ? null : preview.url(), preview == null ? null : preview.expiresInSeconds());
        }).toList();
    }
    private PublicPublication publicView(ReadyMaterials ready) {
        Publication row = ready.row();
        MaterialInput input = ready.input();
        List<PublicImage> images = publicImages(row, accessibleImages(ready));
        List<PublicProduct> products = !service.support.productDownloadsEnabled() ? List.of() : productFacts(ready).stream()
                .map(p -> new PublicProduct(id(p.id), p.title, "第" + p.versionNo + "版", id(p.assetId), p.fileName, p.mimeType, assetUrl(row, p.assetId))).toList();
        List<PublicShare> baidu = input.baiduShares().stream().map(s -> new PublicShare(s.shareUrl, s.extractionCode,
                s.files.stream().map(f -> new PublicFile(id(f.productId), f.remoteFileName)).toList())).toList();
        return new PublicPublication(row.shareCode, id(row.contentVersion), input.title(), "ON_SALE", input.postTitle(),
                PublicationCopyText.body(input.postBody()), input.listingDescription(), images, products, baidu,
                ready.facts() == null ? null : ready.facts().relationCounts(), input.topicKeywords());
    }
    private List<ImageInput> accessibleImages(ReadyMaterials ready) {
        List<ImageInput> images = ready.input().images();
        if (images.isEmpty() || service.support.productDownloadsEnabled()) { return images; }
        Set<Long> hidden = productFacts(ready).stream().map(p -> p.assetId).collect(Collectors.toSet());
        return images.stream().filter(i -> !hidden.contains(i.assetId)).toList();
    }
    private List<ProductFact> productFacts(ReadyMaterials ready) {
        List<Long> ids = ready.input().products().stream().map(MaterialProduct::productId).toList();
        if (ids.isEmpty()) { return List.of(); }
        // A legacy product id already fixes its edition and original asset. New releases also freeze display metadata.
        List<ProductFact> facts = ready.facts() == null ? service.mapper.productFacts(ids) : ready.facts().products();
        Map<Long, ProductFact> byId = facts.stream().collect(Collectors.toMap(p -> p.id, Function.identity()));
        return ids.stream().map(id -> {
            ProductFact fact = byId.get(id);
            if (fact == null || fact.assetId == null) { throw unavailable(); }
            return fact;
        }).toList();
    }
    private record MaterialProduct(Long productId) { }
    private record MaterialInput(String title, String postTitle, String postBody, String listingDescription,
            List<String> topicKeywords, List<MaterialProduct> products, List<ImageInput> images, List<ShareInput> baiduShares) { }
    private record MaterialSnapshot(MaterialInput publication, ReleaseFacts releaseFacts) { }
    private record ReadyMaterials(Publication row, MaterialInput input, ReleaseFacts facts) { }
    private record LivePublication(Publication row, PublicationOperation sale, Snapshot snapshot) {
        RelationQuery scope() { return PublicationService.scope(row.id, snapshot.check()); }
    }
    String sanitize(String html, Publication row, Set<Long> allowed) {
        if (html == null) { return null; }
        Document document = Jsoup.parseBodyFragment(html);
        for (Element image : document.select("img")) {
            String raw = image.attr("data-asset-id");
            if (raw.isBlank()) {
                java.util.regex.Matcher match = java.util.regex.Pattern.compile("(?:asset://|kb-asset:|/asset/)([0-9]+)").matcher(image.attr("src"));
                if (match.find()) { raw = match.group(1); }
            }
            if (!raw.matches("[0-9]+")) { image.remove(); continue; }
            try { Long id = Long.valueOf(raw); if (!allowed.contains(id)) { image.remove(); } else { image.attr("src", relationAssetUrl(row, id)); } }
            catch (NumberFormatException e) { image.remove(); }
        }
        return Jsoup.clean(document.body().html(), "", Safelist.relaxed().removeTags("a").removeAttributes(":all", "style").preserveRelativeLinks(true).removeProtocols("img", "src", "http", "https")
                .addTags("math", "mi", "mo", "mn", "mrow", "mfrac", "msup", "msub").addAttributes("img", "src", "alt"),
                new Document.OutputSettings().prettyPrint(false));
    }
    private Set<Long> hiddenProductAssets(LivePublication live) {
        if (service.support.productDownloadsEnabled()) { return Set.of(); }
        List<Long> ids = live.snapshot().publication().products.stream().map(p -> p.productId).toList();
        List<ProductFact> products = live.snapshot().releaseFacts() == null
                ? (ids.isEmpty() ? List.of() : service.mapper.productFacts(ids)) : live.snapshot().releaseFacts().products();
        return products.stream().map(p -> p.assetId).filter(Objects::nonNull).collect(Collectors.toUnmodifiableSet());
    }
    private static String relationAssetUrl(Publication row, Long assetId) {
        return assetUrl(row, assetId) + "&scope=RELATION";
    }
    private static String assetUrl(Publication row, Long assetId) {
        return "/public/publications/" + row.shareCode + "/assets/" + assetId + "/content?contentVersion=" + row.contentVersion;
    }
    private static PublicationException unavailable() { return fail(404, "SHARE_UNAVAILABLE", "该分享资料不可用"); }
}
