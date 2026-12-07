package com.ruoyi.knowledge.productlibrary;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.productlibrary.mapper.ProductLibraryMapper;
import com.ruoyi.knowledge.storage.IKbAssetService;
import org.junit.jupiter.api.Test;

class ProductLibraryCoverServiceTest {
    private static final String SOURCE_HASH = "a".repeat(64);
    private final ProductLibraryMapper mapper = mock(ProductLibraryMapper.class);
    private final IKbAssetService assets = mock(IKbAssetService.class);
    private final ProductCoverRasterizer rasterizer = mock(ProductCoverRasterizer.class);
    private final ProductCoverFiles files = mock(ProductCoverFiles.class);
    private final ProductCoverJobs jobs = mock(ProductCoverJobs.class);
    private final ProductLibraryCoverService service = new ProductLibraryCoverService(mapper, assets, rasterizer,
            files, jobs);

    @Test
    void archiveOnlyReturnsAnApprovedThumbnailForTheCurrentSourceHash() {
        when(mapper.coverSource("work", "version"))
                .thenReturn(new ProductLibraryRows.CoverSource(17L, "application/zip", 4200, SOURCE_HASH));
        var png = new byte[]{1, 2, 3};
        when(files.read("work", "version", SOURCE_HASH)).thenReturn(null).thenReturn(png).thenReturn(null);

        assertEquals(404, assertThrows(ServiceException.class, () -> service.get("work", "version")).getCode());
        assertArrayEquals(png, service.get("work", "version").png());
        assertEquals(404, assertThrows(ServiceException.class, () -> service.get("work", "version")).getCode());
        verifyNoInteractions(assets, rasterizer);
    }

    @Test
    void missingShelfVersionDoesNotReadAnyApprovedFile() {
        assertEquals(404, assertThrows(ServiceException.class, () -> service.get("work", "old-version")).getCode());
        verifyNoInteractions(files, assets, rasterizer, jobs);
    }

    @Test
    void eligibleArchiveMissSchedulesOnlyTheResolvedVersionAndReturnsRetryStatus() {
        var source = new ProductLibraryRows.CoverSource(17L, "application/zip", 4200, SOURCE_HASH);
        when(mapper.coverSource("work", "version")).thenReturn(source);
        when(jobs.pending("work", "version", source)).thenReturn(true);

        assertEquals(503, assertThrows(ServiceException.class, () -> service.get("work", "version")).getCode());
        verify(jobs).pending("work", "version", source);
        verifyNoInteractions(assets, rasterizer);
    }
}
