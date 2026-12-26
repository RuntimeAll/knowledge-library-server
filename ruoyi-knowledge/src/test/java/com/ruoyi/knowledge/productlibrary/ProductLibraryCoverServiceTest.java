package com.ruoyi.knowledge.productlibrary;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.productlibrary.mapper.ProductLibraryMapper;
import com.ruoyi.knowledge.storage.IKbAssetService;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ProductLibraryCoverServiceTest {
    private static final String SOURCE_HASH = "a".repeat(64);
    private final ProductLibraryMapper mapper = mock(ProductLibraryMapper.class);
    private final IKbAssetService assets = mock(IKbAssetService.class);
    private final ProductCoverRasterizer rasterizer = mock(ProductCoverRasterizer.class);
    private final ProductCoverFiles files = mock(ProductCoverFiles.class);
    private final ProductCoverJobs jobs = mock(ProductCoverJobs.class);
    private final com.ruoyi.knowledge.storage.ShelfImageStore images =
            mock(com.ruoyi.knowledge.storage.ShelfImageStore.class);
    private final ProductLibraryCoverService service = new ProductLibraryCoverService(mapper, assets, rasterizer,
            files, jobs, images);

    @Test void sizeAndRevisionAreIsolatedAndVisibilityIsAlwaysRechecked() throws Exception {
        var first = new ProductLibraryRows.CoverSource(1L, "application/pdf", 2000, SOURCE_HASH);
        var next = new ProductLibraryRows.CoverSource(2L, "application/pdf", 3000, "b".repeat(64));
        when(mapper.coverSource("w", "v")).thenReturn(first, first, next, null);
        when(images.enabled()).thenReturn(true);
        when(images.read(any(), eq(true))).thenReturn(new byte[]{1}, new byte[]{2});
        when(images.read(any(), eq(false))).thenReturn(new byte[]{3});
        assertEquals(1, service.getSized("w", "v", true).png()[0]);
        assertEquals(3, service.getSized("w", "v", false).png()[0]);
        assertEquals(2, service.getSized("w", "v", true).png()[0]);
        assertEquals(404, assertThrows(ServiceException.class, () -> service.getSized("w", "v", true)).getCode());
        verifyNoInteractions(assets, rasterizer);
    }

    @Test void missingImageIsDerivedOnceAndReadAsAnOssThumbnail() throws Exception {
        var source = new ProductLibraryRows.CoverSource(7L, "application/pdf", 1,
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(new byte[]{1})));
        when(mapper.coverSource("w", "v")).thenReturn(source);
        when(assets.openProductCoverSource(7L)).thenReturn(new ByteArrayInputStream(new byte[]{1}));
        when(images.enabled()).thenReturn(true);
        when(images.read(any(), eq(true))).thenReturn(null, new byte[]{5});
        byte[] page = {4};
        when(rasterizer.firstPage(any(), eq("application/pdf"), eq(1L))).thenAnswer(call -> {
            ((InputStream) call.getArgument(0)).read();
            return page;
        });
        assertEquals(5, service.getSized("w", "v", true).png()[0]);
        assertTrue(service.getSized("w", "v", true).oss());
        verify(images).save(any(), eq(page));
        verify(assets).openProductCoverSource(7L);
    }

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

    @Test
    void wordCoverIsBoundToVisibleVersionAndSourceAndNeverFallsBackToTheOriginal() {
        String newHash = "b".repeat(64);
        var old = new ProductLibraryRows.CoverSource(17L, ProductCoverProcess.DOCX, 4200, SOURCE_HASH);
        var updated = new ProductLibraryRows.CoverSource(18L, ProductCoverProcess.DOCX, 4210, newHash);
        byte[] oldPng = {1, 2, 3};
        when(mapper.coverSource("work", "v1")).thenReturn(old);
        when(mapper.coverSource("work", "v2")).thenReturn(updated);
        when(files.read("work", "v1", SOURCE_HASH)).thenReturn(oldPng);
        when(jobs.pending("work", "v2", updated)).thenReturn(true, false);

        assertArrayEquals(oldPng, service.get("work", "v1").png());
        assertEquals(503, assertThrows(ServiceException.class, () -> service.get("work", "v2")).getCode());
        assertEquals(404, assertThrows(ServiceException.class, () -> service.get("work", "v2")).getCode());

        byte[] updatedPng = {4, 5, 6};
        when(files.read("work", "v2", newHash)).thenReturn(updatedPng);
        assertArrayEquals(updatedPng, service.get("work", "v2").png());
        when(mapper.coverSource("work", "v2")).thenReturn(null);
        assertEquals(404, assertThrows(ServiceException.class, () -> service.get("work", "v2")).getCode());
        verifyNoInteractions(assets, rasterizer);
    }

    @Test
    void workerAcceptsOnlyTheDocumentMimeAmongWordFormats(@TempDir Path temp) throws Exception {
        Path executable = Files.createFile(temp.resolve("python"));
        assertTrue(executable.toFile().setExecutable(true));
        Path script = Files.createFile(temp.resolve("submit.py"));
        var process = new ProductCoverProcess(assets, executable.toString(), script.toString(),
                temp.toString(), temp.toString());

        assertTrue(process.supports(new ProductLibraryRows.CoverSource(17L, ProductCoverProcess.DOCX, 100, SOURCE_HASH)));
        assertFalse(process.supports(new ProductLibraryRows.CoverSource(17L, ProductCoverProcess.DOCX,
                16L * 1024 * 1024 + 1, SOURCE_HASH)));
        for (String mime : new String[]{"application/msword", "application/vnd.ms-word.document.macroEnabled.12",
                "application/vnd.openxmlformats-officedocument.wordprocessingml.template", "application/octet-stream"}) {
            assertFalse(process.supports(new ProductLibraryRows.CoverSource(17L, mime, 100, SOURCE_HASH)));
            when(mapper.coverSource("work", "v1")).thenReturn(new ProductLibraryRows.CoverSource(17L, mime, 100, SOURCE_HASH));
            assertEquals(404, assertThrows(ServiceException.class, () -> service.get("work", "v1")).getCode());
        }
        verifyNoInteractions(files, jobs, assets, rasterizer);
    }

    @Test
    void verifiedPdfPageIsAvailableWithoutOpeningAnOriginalOrStartingAWorker() {
        when(mapper.coverSource("work", "version")).thenReturn(
                new ProductLibraryRows.CoverSource(17L, "application/pdf", 4200, SOURCE_HASH));
        byte[] png = {1, 2, 3};
        when(files.read("work", "version", SOURCE_HASH)).thenReturn(png);
        assertArrayEquals(png, service.get("work", "version").png());
        when(mapper.coverSource("work", "version")).thenReturn(null);
        assertEquals(404, assertThrows(ServiceException.class, () -> service.get("work", "version")).getCode());
        verifyNoInteractions(assets, rasterizer, jobs);
    }

    @Test
    void pdfWithoutAVerifiedDerivativeStillRendersItsOwnSource() throws Exception {
        byte[] original = {1, 3, 5, 7};
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(original));
        var source = new ProductLibraryRows.CoverSource(17L, "application/pdf", original.length, hash);
        when(mapper.coverSource("work", "version")).thenReturn(source);
        when(assets.openProductCoverSource(17L)).thenReturn(new ByteArrayInputStream(original));
        byte[] png = {2, 4, 6};
        when(rasterizer.render(any(InputStream.class), eq("application/pdf"), eq((long) original.length)))
                .thenAnswer(call -> {
                    assertArrayEquals(original, call.getArgument(0, InputStream.class).readAllBytes());
                    return png;
                });

        assertArrayEquals(png, service.get("work", "version").png());
        verify(files).read("work", "version", hash);
        verifyNoInteractions(jobs);
    }
}
