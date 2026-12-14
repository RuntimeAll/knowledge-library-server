package com.ruoyi.knowledge.importing;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.SecurityUtils;
import com.ruoyi.knowledge.importing.domain.KbImportBatch;
import com.ruoyi.knowledge.importing.domain.KbImportItem;
import com.ruoyi.knowledge.importing.domain.KbImportResource;
import com.ruoyi.knowledge.importing.mapper.KbImportMapper;
import com.ruoyi.knowledge.storage.IKbAssetService;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.springframework.security.core.context.SecurityContextHolder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class KbImportLookupTest {
    private static final String KEY = "PRD-102:Variant:001";
    private final KbImportMapper mapper = mock(KbImportMapper.class);
    private final KbImportItemWorker worker = mock(KbImportItemWorker.class);
    private final IKbAssetService assets = mock(IKbAssetService.class);
    private final KbImportLeaseManager leases = mock(KbImportLeaseManager.class);
    private final KbImportServiceImpl service = new KbImportServiceImpl(mapper, null, null, worker, assets, null, leases);

    @Test
    void exactOriginalKeyReturnsOnlyPersistedDetailWithoutTakingLease() {
        KbImportBatch batch = batch("agent", KEY);
        batch.setStatus("PROCESSING");
        List<KbImportItem> items = List.of(new KbImportItem());
        List<KbImportResource> resources = List.of(new KbImportResource());
        when(mapper.selectByKey("agent", KEY)).thenReturn(batch);
        when(mapper.selectItems(29L)).thenReturn(items);
        when(mapper.selectResources(29L)).thenReturn(resources);
        try (MockedStatic<SecurityUtils> login = mockStatic(SecurityUtils.class)) {
            login.when(SecurityUtils::getUsername).thenReturn("agent");
            KbImportBatch receipt = service.getByKey(KEY);
            assertEquals(29L, receipt.getBatchId());
            assertEquals("PROCESSING", receipt.getStatus());
            assertEquals(items, receipt.getItems());
            assertEquals(resources, receipt.getResources());
        }
        verify(mapper).selectByKey("agent", KEY);
        verify(mapper).selectItems(29L);
        verify(mapper).selectResources(29L);
        verifyNoMoreInteractions(mapper);
        verifyNoInteractions(assets, worker, leases);
    }

    @Test
    void foreignMissingAndCollationOnlyMatchesAreIndistinguishable() {
        when(mapper.selectByKey("someone-else", KEY)).thenReturn(batch("agent", KEY));
        when(mapper.selectByKey("agent", "prd-102:variant:001")).thenReturn(batch("agent", KEY));
        when(mapper.selectByKey("agent", KEY + " ")).thenReturn(batch("agent", KEY));
        try (MockedStatic<SecurityUtils> login = mockStatic(SecurityUtils.class)) {
            login.when(SecurityUtils::getUsername).thenReturn("someone-else");
            assertNotFound(KEY);
            login.when(SecurityUtils::getUsername).thenReturn("agent");
            assertNotFound("unknown");
            assertNotFound("prd-102:variant:001");
            assertNotFound(KEY + " ");
        }
        verify(mapper).selectByKey("someone-else", KEY);
        verify(mapper).selectByKey("agent", "unknown");
        verify(mapper).selectByKey("agent", "prd-102:variant:001");
        verify(mapper).selectByKey("agent", KEY + " ");
        verifyNoMoreInteractions(mapper);
        verifyNoInteractions(assets, worker, leases);
    }

    @Test
    void invalidKeyFailsBeforeLookup() {
        assertEquals(400, assertThrows(ServiceException.class, () -> service.getByKey(null)).getCode());
        assertEquals(400, assertThrows(ServiceException.class, () -> service.getByKey(" ")).getCode());
        assertEquals(400, assertThrows(ServiceException.class, () -> service.getByKey("x".repeat(129))).getCode());
        verifyNoInteractions(mapper, assets, worker, leases);
    }

    @Test
    void lookupByIdRequiresAnAuthenticatedOwnerBeforeReadingDetails() {
        when(mapper.selectBatch(29L)).thenReturn(batch("agent", KEY));
        try (MockedStatic<SecurityUtils> login = mockStatic(SecurityUtils.class)) {
            login.when(SecurityUtils::getUsername).thenReturn("other-account");
            ServiceException other = assertThrows(ServiceException.class, () -> service.get(29L));
            ServiceException missing = assertThrows(ServiceException.class, () -> service.get(30L));
            assertEquals(404, other.getCode());
            assertEquals(other.getCode(), missing.getCode());
            assertEquals(other.getMessage(), missing.getMessage());
            assertEquals(404, assertThrows(ServiceException.class, () -> service.resume(29L, null)).getCode());

            login.when(SecurityUtils::getUsername).thenReturn("agent");
            assertEquals(29L, service.get(29L).getBatchId());
        }
        verify(mapper, org.mockito.Mockito.times(3)).selectBatch(29L);
        verify(mapper).selectBatch(30L);
        verify(mapper).selectItems(29L);
        verify(mapper).selectResources(29L);
        verifyNoMoreInteractions(mapper);
        verifyNoInteractions(assets, worker, leases);
    }

    @Test
    void lookupByIdRejectsMissingSessionBeforeSearchingForTheBatch() {
        SecurityContextHolder.clearContext();
        assertEquals(401, assertThrows(ServiceException.class, () -> service.get(29L)).getCode());
        verifyNoInteractions(mapper, assets, worker, leases);
    }

    private void assertNotFound(String key) {
        ServiceException failure = assertThrows(ServiceException.class, () -> service.getByKey(key));
        assertEquals(404, failure.getCode());
        assertEquals("导入批次不存在或无权读取", failure.getMessage());
    }

    private static KbImportBatch batch(String owner, String key) {
        KbImportBatch batch = new KbImportBatch();
        batch.setBatchId(29L);
        batch.setCreateBy(owner);
        batch.setIdempotencyKey(key);
        return batch;
    }
}
