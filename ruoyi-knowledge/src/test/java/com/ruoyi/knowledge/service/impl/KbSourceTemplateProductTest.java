package com.ruoyi.knowledge.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.alibaba.fastjson2.JSON;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.catalog.KbCatalogProfile;
import com.ruoyi.knowledge.domain.KbProduct;
import com.ruoyi.knowledge.layout.KbSourceTemplateArchive;
import com.ruoyi.knowledge.mapper.KbMaterialMapper;
import com.ruoyi.knowledge.mapper.KbProductMapper;
import com.ruoyi.knowledge.productlibrary.ProductLibraryRegistrar;
import com.ruoyi.knowledge.review.KbReviewService;
import com.ruoyi.knowledge.service.IKbCatalogService;
import com.ruoyi.knowledge.service.IKbMaterialService;
import com.ruoyi.knowledge.storage.IKbAssetService;
import com.ruoyi.knowledge.storage.domain.KbAsset;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class KbSourceTemplateProductTest {
    private final KbProductMapper mapper = mock(KbProductMapper.class);
    private final IKbAssetService assets = mock(IKbAssetService.class);
    private final ProductLibraryRegistrar library = mock(ProductLibraryRegistrar.class);
    private final KbProductServiceImpl service = new KbProductServiceImpl(mapper, mock(KbMaterialMapper.class), assets,
            mock(IKbMaterialService.class), mock(IKbCatalogService.class), mock(KbReviewService.class), library);

    @Test
    void studentAndAnswerHaveIndependentImmutableFilesAndOneTemplateIdentity() {
        Map<Long, KbProduct> stored = new HashMap<>();
        when(mapper.insert(any())).thenAnswer(call -> {
            KbProduct input = call.getArgument(0);
            input.setId(stored.size() + 101L);
            stored.put(input.getId(), input);
            return 1;
        });
        when(mapper.selectById(any())).thenAnswer(call -> stored.get(call.getArgument(0)));

        var student = file("STUDENT", 11L);
        var answer = file("INLINE_ANSWER", 12L);
        var mainBinding = archive("STUDENT", "c");
        var answerBinding = archive("INLINE_ANSWER", "d");
        when(assets.requireOriginal(11L)).thenReturn(pdf("c"));
        when(assets.requireOriginal(12L)).thenReturn(pdf("d"));

        var main = service.create(student, mainBinding);
        answer.setPrimaryProductId(main.getId());
        var attached = service.create(answer, answerBinding);

        for (var product : new KbProduct[] {main, attached}) {
            var expected = product == main ? mainBinding : answerBinding;
            var readback = service.get(product.getId());
            var storedArchive = JSON.parseObject(readback.getSnapshotJson()).getJSONObject("v2Archive");
            assertEquals("39", storedArchive.getJSONObject("templateRef").getString("templateId"));
            assertEquals("66", storedArchive.getJSONObject("templateRef").getString("templateVersionId"));
            assertEquals(expected.fileSha256(), storedArchive.getString("fileSha256"));
            assertEquals(expected.role(), storedArchive.getString("role"));
            assertEquals(expected, KbSourceTemplateArchive.readSnapshot(readback.getSnapshotJson()));
            assertNull(readback.getRenderJobId());
            assertNull(readback.getRenderOutputKey());
        }
        verify(library).registerAttached(attached, main.getId());
    }

    @Test
    void mismatchedFileHashRoleOrPairedVersionCannotBePersisted() {
        var main = file("STUDENT", 11L);
        main.setId(101L);
        var mainSnapshot = JSON.parseObject("{}");
        mainSnapshot.put("v2Archive", archive("STUDENT", "c"));
        main.setSnapshotJson(JSON.toJSONString(mainSnapshot));
        when(mapper.selectById(101L)).thenReturn(main);
        when(assets.requireOriginal(12L)).thenReturn(pdf("d"));

        var answer = file("INLINE_ANSWER", 12L);
        assertEquals(400, assertThrows(ServiceException.class,
                () -> service.create(answer, archive("INLINE_ANSWER", "d"))).getCode());

        var student = file("STUDENT", 12L);
        student.setPrimaryProductId(101L);
        assertEquals(400, assertThrows(ServiceException.class,
                () -> service.create(student, archive("STUDENT", "d"))).getCode());

        answer.setPrimaryProductId(101L);
        assertEquals(409, assertThrows(ServiceException.class,
                () -> service.create(answer, archive("INLINE_ANSWER", "c"))).getCode());
        assertEquals(409, assertThrows(ServiceException.class,
                () -> service.create(answer, archive("STUDENT", "d"))).getCode());
        assertEquals(409, assertThrows(ServiceException.class, () -> service.create(answer)).getCode());
        var mismatch = archive("INLINE_ANSWER", "d");
        var wrongSource = new KbSourceTemplateArchive(mismatch.templateRef(), "70522", mismatch.sourceSha256(),
                mismatch.fileSha256(), mismatch.role());
        assertEquals(409, assertThrows(ServiceException.class,
                () -> service.create(answer, wrongSource)).getCode());

        when(assets.requireOriginal(12L)).thenReturn(pdf("c"));
        var repeatedFile = archive("INLINE_ANSWER", "c");
        assertEquals(409, assertThrows(ServiceException.class,
                () -> service.create(answer, repeatedFile)).getCode());
        verify(mapper, never()).insert(any());
    }

    @Test
    void ordinaryArchiveDoesNotGainASourceTemplateAssociation() {
        var input = file("STUDENT", 11L);
        input.setSnapshotJson("{\"v2Archive\":{}}");
        when(assets.requireOriginal(11L)).thenReturn(pdf("c"));
        when(mapper.insert(input)).thenAnswer(call -> {
            input.setId(101L);
            return 1;
        });
        when(mapper.selectById(101L)).thenReturn(input);

        var readback = service.create(input);
        assertFalse(JSON.parseObject(readback.getSnapshotJson()).containsKey("v2Archive"));
    }

    private static KbSourceTemplateArchive archive(String role, String fileDigestCharacter) {
        return new KbSourceTemplateArchive(new KbSourceTemplateArchive.TemplateRef("39", "66", 1, "a".repeat(64)),
                "70521", "b".repeat(64), fileDigestCharacter.repeat(64), role);
    }

    private static KbProduct file(String role, long assetId) {
        var product = new KbProduct();
        product.setTitle("本机排版");
        product.setAssetId(assetId);
        var profile = new KbCatalogProfile();
        profile.setAudienceRole(role);
        product.setProfile(profile);
        return product;
    }

    private static KbAsset pdf(String digestCharacter) {
        var asset = new KbAsset();
        asset.setStatus("READY");
        asset.setContentType("application/pdf");
        asset.setSha256(digestCharacter.repeat(64));
        return asset;
    }
}
