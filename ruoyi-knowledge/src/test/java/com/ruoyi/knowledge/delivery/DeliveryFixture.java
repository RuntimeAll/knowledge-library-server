package com.ruoyi.knowledge.delivery;

import com.alibaba.fastjson2.JSON;
import com.ruoyi.knowledge.catalog.KbCatalogProfile;
import com.ruoyi.knowledge.delivery.DeliveryEvidence.Item;
import com.ruoyi.knowledge.delivery.DeliveryEvidence.SourceSlot;
import com.ruoyi.knowledge.delivery.DeliveryEvidence.Template;
import com.ruoyi.knowledge.domain.KbMaterial;
import com.ruoyi.knowledge.domain.KbProduct;
import com.ruoyi.knowledge.domain.KbQuestion;
import com.ruoyi.knowledge.dto.KbAgentProductRequest;
import com.ruoyi.knowledge.importing.KbCurrentPartProjection;
import com.ruoyi.knowledge.layout.IKbExperienceService;
import com.ruoyi.knowledge.layout.IKbRenderService;
import com.ruoyi.knowledge.layout.KbExperienceVersion;
import com.ruoyi.knowledge.layout.KbLayoutAsset;
import com.ruoyi.knowledge.layout.KbTemplateDefinition;
import com.ruoyi.knowledge.layout.KbTemplateSource;
import com.ruoyi.knowledge.mapper.KbAgentSubmissionMapper;
import com.ruoyi.knowledge.mapper.KbCompositionMapper;
import com.ruoyi.knowledge.mapper.KbMaterialMapper;
import com.ruoyi.knowledge.mapper.KbProductMapper;
import com.ruoyi.knowledge.mapper.KbQuestionMapper;
import com.ruoyi.knowledge.productlibrary.ProductLibraryQueryService;
import com.ruoyi.knowledge.productlibrary.ProductLibraryRegistrar;
import com.ruoyi.knowledge.review.KbReviewService;
import com.ruoyi.knowledge.service.IKbCatalogService;
import com.ruoyi.knowledge.service.IKbMaterialService;
import com.ruoyi.knowledge.service.IKbQuestionService;
import com.ruoyi.knowledge.service.IKbSourceService;
import com.ruoyi.knowledge.service.impl.KbAgentIngestionServiceImpl;
import com.ruoyi.knowledge.service.impl.KbProductServiceImpl;
import com.ruoyi.knowledge.storage.IKbAssetService;
import com.ruoyi.knowledge.storage.domain.KbAsset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

final class DeliveryFixture {
    private static final List<Integer> ORIGINAL = List.of(11, 13, 17, 18, 19);
    static final DeliveryView.Access ACCESS = new DeliveryView.Access(true, true, true, true, true);
    static final String HASH = "a".repeat(64);
    final IKbAssetService assets = mock(IKbAssetService.class);
    final IKbRenderService renders = mock(IKbRenderService.class);
    final ProductLibraryQueryService library = mock(ProductLibraryQueryService.class);
    final ProductLibraryRegistrar registrar = mock(ProductLibraryRegistrar.class);
    final IKbQuestionService questions = mock(IKbQuestionService.class);
    final KbQuestionMapper locks = mock(KbQuestionMapper.class);
    final KbReviewService reviews = mock(KbReviewService.class);
    final DeliveryEvidenceAttachment attachment;
    final KbCurrentPartProjection projection = mock(KbCurrentPartProjection.class);
    final KbExperienceVersion published = template();
    final KbAgentIngestionServiceImpl submit;
    final DeliveryService lookup;

    DeliveryFixture(KbProductMapper files, KbAgentSubmissionMapper keys, DeliveryBindings bindings) {
        var templates = mock(IKbExperienceService.class);
        when(templates.usableVersionForArchive(40L, 70L)).thenReturn(published);
        var materials = mock(KbMaterialMapper.class);
        when(materials.lockById(44L)).thenReturn(new KbMaterial());
        var compositions = mock(KbCompositionMapper.class);
        when(compositions.version(44L, 2)).thenReturn(tree());
        when(locks.lockById(any())).thenAnswer(call -> question(call.getArgument(0)));
        when(questions.get(any())).thenAnswer(call -> question(call.getArgument(0)));
        var verifier = new DeliveryVerifier(templates, materials, compositions, locks, questions, projection, reviews);
        when(reviews.contentHash(any())).thenReturn(HASH);
        when(locks.lockDeliveryQuestions(any())).thenAnswer(call ->
                call.<List<Long>>getArgument(0).stream().map(DeliveryFixture::question).toList());
        var catalog = mock(IKbCatalogService.class);
        doAnswer(call -> {
            KbProduct product = call.getArgument(2);
            if (product.getProfile() == null) { product.setProfile(profile()); }
            return null;
        }).when(catalog).enrich(eq("PRODUCT"), any(), any());
        var products = new KbProductServiceImpl(files, materials, assets, mock(IKbMaterialService.class),
                catalog, mock(KbReviewService.class), registrar, verifier);
        when(assets.getAsset(any())).thenAnswer(call -> pdf(call.getArgument(0)));
        when(assets.requireOriginal(any())).thenAnswer(call -> pdf(call.getArgument(0)));
        submit = new KbAgentIngestionServiceImpl(keys, mock(IKbSourceService.class), products, templates);
        lookup = new DeliveryService(products, library, assets, renders, bindings);
        attachment = new DeliveryEvidenceAttachment(files, products, assets, bindings, verifier);
    }

    DeliveryView read(KbProduct product) {
        return lookup.read(DeliveryQuery.parse(product.getId().toString(), Map.of(
                "assetId", List.of(product.getAssetId().toString()),
                "versionNo", List.of(product.getVersionNo().toString()))), ACCESS);
    }

    static KbAgentProductRequest request(String side, long asset, Long previous) {
        var file = new KbProduct();
        file.setTitle("合成打卡");
        file.setAssetId(asset);
        file.setPreviousProductId(previous);
        var items = new ArrayList<Item>();
        for (int pos : ORIGINAL) {
            if (previous != null && pos == 11) { continue; }
            String key = "uuid-" + pos;
            var q = question((long) pos);
            items.add(new Item(items.size() + 1, "44@2/" + key, Integer.toString(pos), "0",
                    pos == 13 ? null : q.getContentRevisionId().toString(), HASH, new SourceSlot("44", 2, key),
                    pos, "", List.of(), pos < 18 ? 1 : 2, 3, null, null));
        }
        var ref = new Template("40", "70", 1, HASH, "42", "b".repeat(64));
        var proof = new DeliveryEvidence("kb-delivery-evidence/v1", "EXTERNAL_ROSTER", "OWN_USE_DRAFT", ref,
                side, "RED_APPENDIX", pdf(asset).getSha256(), "d".repeat(64), 3, "qa:page-check", items);
        return new KbAgentProductRequest("file-" + asset, file, profile(), null, null, null,
                List.of(), null, null, null, proof);
    }

    static KbQuestion question(long id) {
        var q = new KbQuestion();
        q.setId(id);
        q.setRowVersion(0L);
        q.setSubject("MATH");
        q.setContentHash(HASH);
        q.setContentRevisionId(id == 13 ? null : id + 100L);
        return q;
    }

    static KbAsset pdf(long id) {
        var asset = new KbAsset();
        asset.setAssetId(id);
        asset.setStatus("READY");
        asset.setContentType("application/pdf");
        asset.setOriginalName("练习.pdf");
        asset.setFileSize(200L);
        asset.setSha256(String.format("%064x", id));
        return asset;
    }

    private static KbCatalogProfile profile() {
        var profile = new KbCatalogProfile();
        profile.setSubject("MATH");
        profile.setResourceType("DAILY_PRACTICE");
        profile.setOriginKind("AUTHORED");
        profile.setAudienceRole("COMBINED");
        profile.setCatalogStatus("DRAFT");
        profile.setProvenanceStatus("UNKNOWN");
        return profile;
    }

    private static String tree() {
        var slots = new ArrayList<Map<String, Object>>();
        for (int pos = 19; pos >= 1; pos--) {
            slots.add(Map.of("nodeId", "root", "slotId", "uuid-" + pos, "seq", pos,
                    "questionId", Integer.toString(pos)));
        }
        return JSON.toJSONString(Map.of("title", "原卷", "type", "EXAM", "scoringMode", "NONE",
                "nodes", List.of(Map.of("nodeId", "root", "level", "ROOT", "title", "全部", "sortOrder", 1)),
                "slots", slots));
    }

    private static KbExperienceVersion template() {
        var version = new KbExperienceVersion();
        version.setId(70L);
        version.setExperienceId(40L);
        version.setVersionNo(1);
        version.setStatus("PUBLISHED");
        version.setSchemaVersion("kb-source-template/v1");
        version.setDefinitionHash(HASH);
        var source = new KbTemplateSource();
        source.setEntryResourceKey("package");
        var definition = new KbTemplateDefinition();
        definition.setSource(source);
        version.setDefinition(definition);
        var sourceFile = new KbLayoutAsset();
        sourceFile.setAssetId(42L);
        sourceFile.setSha256("b".repeat(64));
        sourceFile.setAssetRole("TEMPLATE_SOURCE");
        sourceFile.setResourceKey("package");
        version.setAssets(List.of(sourceFile));
        return version;
    }
}
