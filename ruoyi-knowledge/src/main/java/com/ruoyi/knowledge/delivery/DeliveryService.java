package com.ruoyi.knowledge.delivery;

import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.delivery.DeliveryView.Access;
import com.ruoyi.knowledge.delivery.DeliveryView.Download;
import com.ruoyi.knowledge.delivery.DeliveryView.Position;
import com.ruoyi.knowledge.delivery.DeliveryView.Template;
import com.ruoyi.knowledge.domain.KbProduct;
import com.ruoyi.knowledge.layout.IKbRenderService;
import com.ruoyi.knowledge.productlibrary.ProductLibraryQueryService;
import com.ruoyi.knowledge.service.IKbProductService;
import com.ruoyi.knowledge.storage.IKbAssetService;
import com.ruoyi.knowledge.storage.domain.KbAsset;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.ruoyi.knowledge.delivery.DeliveryEvidence.current;
import static com.ruoyi.knowledge.delivery.DeliveryEvidence.digest;

@Service
public class DeliveryService {
    private final IKbProductService products;
    private final ProductLibraryQueryService library;
    private final IKbAssetService assets;
    private final IKbRenderService renders;
    private final DeliveryBindings bindings;

    public DeliveryService(IKbProductService products, ProductLibraryQueryService library, IKbAssetService assets,
                           IKbRenderService renders, DeliveryBindings bindings) {
        this.products = products;
        this.library = library;
        this.assets = assets;
        this.renders = renders;
        this.bindings = bindings;
    }

    @Transactional(readOnly = true)
    public DeliveryView read(DeliveryQuery query, Access access) {
        var file = products.get(query.productId());
        current(file != null && Objects.equals(file.getId(), query.productId()));
        String assetId = Objects.toString(file.getAssetId(), null);
        current(query.assetId() == null || query.assetId().equals(assetId)
                && query.versionNo().equals(file.getVersionNo()));
        var gaps = new LinkedHashSet<String>();
        var asset = asset(file, gaps);
        String sha = asset == null ? null : asset.getSha256();
        current(query.sha256() == null || query.sha256().equals(sha));
        Integer memberPages = member(query, assetId, sha);
        var profile = file.getProfile();
        var snapshot = DeliveryProofs.snapshot(file, gaps);
        var external = DeliveryProofs.external(snapshot, sha, gaps);
        var archive = snapshot.getJSONObject("v2Archive");
        if (archive != null && archive.getString("fileSha256") != null && sha != null) {
            current(sha.equals(archive.getString("fileSha256")));
        }
        var template = template(file, archive, external, access, gaps);
        var items = List.<Position>of();
        if (access.questions()) {
            items = DeliveryProofs.positions(file, snapshot, external, access.materials(), gaps);
        } else { gaps.add("QUESTION_FORBIDDEN"); }
        if (external == null || external.ordinary()) { gaps.add("LAYOUT_UNKNOWN"); }
        if (!access.assets()) { gaps.add("ASSET_FORBIDDEN"); }
        var download = download(query, access, asset, gaps);
        Integer pages = external == null ? memberPages : external.pageCount();
        current(memberPages == null || memberPages.equals(pages));
        var freeze = snapshot.getJSONObject("questionRosterFreeze");
        String roster = external == null ? null : external.rosterSha256();
        if (freeze != null && access.questions()) {
            current(sha == null || sha.equals(freeze.getString("pdfSha256")));
            roster = freeze.getString("rosterSha256");
        }
        return new DeliveryView(file.getId().toString(), file.getVersionNo(), assetId, access.assets() ? sha : null,
                access.assets() && asset != null ? asset.getOriginalName() : null,
                access.assets() && asset != null ? asset.getFileSize() : null,
                query.workId(), query.versionId(), query.memberId(), profile == null ? null : profile.getAudienceRole(),
                profile == null ? null : profile.getCatalogStatus(), external == null || external.ordinary() ? "UNKNOWN" : external.sourceVisibility(),
                external == null || external.ordinary() ? "UNKNOWN" : external.answerLayout(), template, status(gaps, access, items),
                List.copyOf(gaps), pages, access.questions() ? roster : null,
                access.questions() && external != null ? external.reviewRef() : null, items, download);
    }

    private Integer member(DeliveryQuery query, String assetId, String sha) {
        if (query.workId() == null) { return null; }
        var version = library.version(query.workId(), query.versionId());
        current(query.workId().equals(version.workId()) && query.versionId().equals(version.id()));
        var selected = version.files().stream().filter(f -> query.memberId().equals(f.id())).toList();
        current(selected.size() == 1);
        var file = selected.get(0);
        current(Long.toString(query.productId()).equals(file.productId()) && assetId != null
                && assetId.equals(file.assetId()) && file.available() && digest(sha) && sha.equals(file.sha256()));
        return file.pageCount();
    }

    private KbAsset asset(KbProduct file, Set<String> gaps) {
        try {
            var asset = assets.getAsset(file.getAssetId());
            if (asset != null && "READY".equals(asset.getStatus()) && digest(asset.getSha256())
                    && Objects.equals(asset.getAssetId(), file.getAssetId())) {
                return asset;
            }
        } catch (ServiceException unavailable) {
            gaps.add("FILE_UNAVAILABLE");
        }
        gaps.add("FILE_UNAVAILABLE");
        return null;
    }

    private Download download(DeliveryQuery query, Access access, KbAsset asset, Set<String> gaps) {
        if (!access.download()) {
            gaps.add("DOWNLOAD_FORBIDDEN");
        } else if (asset != null) {
            try {
                renders.assertAssetDownload(asset.getAssetId());
                return new Download(query.workId() == null ? "ASSET" : "WORK_MEMBER");
            } catch (ServiceException denied) {
                gaps.add("DOWNLOAD_FORBIDDEN");
            }
        }
        return new Download("UNAVAILABLE");
    }

    private Template template(KbProduct file, JSONObject archive, DeliveryEvidence external,
                              Access access, Set<String> gaps) {
        if (!access.experience()) { gaps.add("TEMPLATE_FORBIDDEN"); return Template.unknown(); }
        if (external != null && external.template() != null) {
            var t = external.template();
            return new Template(t.experienceId(), t.templateVersionId(), t.versionNo(), t.definitionHash(),
                    access.assets() ? t.sourceAssetId() : null, access.assets() ? t.sourceSha256() : null,
                    "EXTERNAL_ROSTER");
        }
        var frozen = archive == null ? null : archive.getJSONObject("templateRef");
        if (frozen != null && frozen.getString("templateVersionId") != null) {
            return new Template(frozen.getString("templateId"), frozen.getString("templateVersionId"),
                    frozen.getInteger("versionNo"), frozen.getString("definitionHash"),
                    access.assets() ? archive.getString("sourceAssetId") : null,
                    access.assets() ? archive.getString("sourceSha256") : null, "FROZEN");
        }
        var rows = bindings.forFile(file.getId(), file.getRenderJobId());
        if (rows.size() != 1) {
            gaps.add(rows.isEmpty() ? "TEMPLATE_MISSING" : "TEMPLATE_AMBIGUOUS");
            return Template.unknown();
        }
        var ref = rows.get(0);
        if (frozen != null) {
            current(Objects.equals(ref.experienceId(), frozen.getString("templateId"))
                    && Objects.equals(ref.versionNo(), frozen.getInteger("versionNo"))
                    && Objects.equals(ref.definitionHash(), frozen.getString("definitionHash")));
        }
        if ("MANUAL".equals(ref.binding())) { gaps.add("MANUAL_BINDING_ONLY"); }
        if (ref.versionNo() == null || ref.definitionHash() == null) { gaps.add("TEMPLATE_VERSION_MISSING"); }
        return ref;
    }

    private static String status(Set<String> gaps, Access access, List<Position> items) {
        if (access.questions() && items.isEmpty()) { return "UNRECORDED"; }
        return gaps.isEmpty() ? "COMPLETE" : "PARTIAL";
    }
}
