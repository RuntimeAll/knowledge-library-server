package com.ruoyi.knowledge.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.catalog.KbCatalogProfile;
import com.ruoyi.knowledge.domain.KbProduct;
import com.ruoyi.knowledge.mapper.KbMaterialMapper;
import com.ruoyi.knowledge.mapper.KbProductMapper;
import com.ruoyi.knowledge.productlibrary.ProductLibraryRegistrar;
import com.ruoyi.knowledge.review.KbReviewService;
import com.ruoyi.knowledge.service.IKbCatalogService;
import com.ruoyi.knowledge.service.IKbMaterialService;
import com.ruoyi.knowledge.service.IKbProductService.RemovalMode;
import com.ruoyi.knowledge.storage.IKbAssetService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class KbProductRemovalTest {
    private final KbProductMapper mapper = mock(KbProductMapper.class);
    private final IKbCatalogService catalog = mock(IKbCatalogService.class);
    private final IKbAssetService assets = mock(IKbAssetService.class);
    private final ProductLibraryRegistrar works = mock(ProductLibraryRegistrar.class);
    private final KbProductServiceImpl service = new KbProductServiceImpl(mapper, mock(KbMaterialMapper.class),
            assets, mock(IKbMaterialService.class), catalog, mock(KbReviewService.class), works);

    @BeforeEach
    void loadFixture() {
        KbProduct file = new KbProduct();
        file.setId(53L);
        file.setTitle("隔离成品样本");
        file.setAssetId(84L);
        file.setRowVersion(3L);
        when(mapper.lockById(53L)).thenReturn(file);
    }

    @Test
    void deletesOnlyUnreferencedFileRecordAndItsCatalogRelations() {
        when(mapper.deleteById(53L)).thenReturn(1);
        assertEquals(RemovalMode.DELETED, service.removeFromLibrary(53L, 3L, "test").mode());
        verify(catalog).delete("PRODUCT", 53L);
        verify(mapper).deleteById(53L);
        verify(mapper, never()).retireCatalog(any(), any());
        verify(mapper, never()).excludeTemplateBindings(any(), any());
        verifyNoInteractions(assets);
    }

    @Test
    void retiresSharedMainFileWithoutTouchingHistoryRelations() {
        when(works.fileReferenced(53L)).thenReturn(true);
        when(mapper.advanceRemovalVersion(53L, 3L, "test")).thenReturn(1);
        assertEquals(RemovalMode.RETIRED, service.removeFromLibrary(53L, 3L, "test").mode());
        verify(mapper).retireCatalog(53L, "test");
        verify(mapper).excludeTemplateBindings(53L, "test");
        verify(mapper, never()).deleteById(any());
        verifyNoInteractions(catalog, assets);
    }

    @Test
    void retiresFileWithOnlyLaterVersionReferenceAndKeepsId() {
        when(mapper.countNewerVersions(53L)).thenReturn(1L);
        when(mapper.advanceRemovalVersion(53L, 3L, "test")).thenReturn(1);
        assertEquals(RemovalMode.RETIRED, service.removeFromLibrary(53L, 3L, "test").mode());
        verify(mapper).retireCatalog(53L, "test");
        verify(mapper).excludeTemplateBindings(53L, "test");
        verifyNoInteractions(catalog, assets);
    }

    @Test
    void retryOnRetiredFileCleansStaleBindingsWithoutChangingProductAgain() {
        when(works.fileReferenced(53L)).thenReturn(true);
        when(mapper.selectCatalogStatus(53L)).thenReturn("RETIRED");
        assertEquals(RemovalMode.RETIRED, service.removeFromLibrary(53L, 3L, "test").mode());
        verify(mapper, never()).advanceRemovalVersion(any(), any(), any());
        verify(mapper).excludeTemplateBindings(53L, "test");
        verify(mapper, never()).retireCatalog(any(), any());
        verify(mapper, never()).deleteById(any());
    }

    @Test
    void incompleteRenderIsProtectedAndSucceededRenderKeepsOriginalOutput() {
        KbProduct file = mapper.lockById(53L);
        file.setRenderJobId(9L);
        when(mapper.selectRenderOutputStatus(9L)).thenReturn("RUNNING", "SUCCEEDED");
        when(mapper.advanceRemovalVersion(53L, 3L, "test")).thenReturn(1);

        assertEquals(409, assertThrows(ServiceException.class,
                () -> service.removeFromLibrary(53L, 3L, "test")).getCode());
        assertEquals(RemovalMode.RETIRED, service.removeFromLibrary(53L, 3L, "test").mode());

        verify(mapper).retireCatalog(53L, "test");
        verify(mapper).excludeTemplateBindings(53L, "test");
        verify(mapper, never()).deleteById(any());
        verifyNoInteractions(catalog, assets);
    }

    @Test
    void catalogRetirementAlsoUnbindsWithoutAffectingAnOrdinaryEdit() {
        KbProduct old = mapper.lockById(53L);
        when(mapper.selectById(53L)).thenReturn(old);
        KbProduct patch = new KbProduct();
        patch.setId(53L);
        patch.setUpdateBy("admin");
        patch.setRowVersion(3L);
        when(mapper.update(patch)).thenReturn(1);
        service.update(patch);
        verify(mapper, never()).excludeTemplateBindings(any(), any());

        var profile = new KbCatalogProfile();
        profile.setCatalogStatus("RETIRED");
        patch.setProfile(profile);
        service.update(patch);

        verify(mapper).excludeTemplateBindings(53L, "admin");
        verify(mapper, never()).deleteById(any());
    }

    @Test
    void staleVersionAndDeliveryReferenceBothPreventMutation() {
        assertEquals(409, assertThrows(ServiceException.class,
                () -> service.removeFromLibrary(53L, 2L, "test")).getCode());
        verify(mapper, never()).countDeliveryReferences(any(), any());

        when(mapper.countDeliveryReferences(53L, 84L)).thenReturn(1L);
        assertEquals(409, assertThrows(ServiceException.class,
                () -> service.removeFromLibrary(53L, 3L, "test")).getCode());
        verify(mapper, never()).deleteById(any());
        verify(mapper, never()).retireCatalog(any(), any());
        verify(mapper, never()).excludeTemplateBindings(any(), any());
        verifyNoInteractions(catalog, assets, works);
    }
}
