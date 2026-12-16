package com.ruoyi.knowledge.service.impl;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.domain.*;
import com.ruoyi.knowledge.dto.KbAgentProductRequest;
import com.ruoyi.knowledge.layout.IKbExperienceService;
import com.ruoyi.knowledge.layout.KbExperienceVersion;
import com.ruoyi.knowledge.layout.KbLayoutAsset;
import com.ruoyi.knowledge.layout.KbSourceTemplateArchive;
import com.ruoyi.knowledge.layout.KbTemplateDefinition;
import com.ruoyi.knowledge.layout.KbTemplateSource;
import com.ruoyi.knowledge.mapper.KbAgentSubmissionMapper;
import com.ruoyi.knowledge.service.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class KbAgentIngestionTest {
    @Test
    void sameKeyReturnsOriginalVersionButChangedPayloadIsRejected() {
        var mapper = mock(KbAgentSubmissionMapper.class);
        var products = mock(IKbProductService.class);
        var service = new KbAgentIngestionServiceImpl(mapper, mock(IKbSourceService.class), products, mock(IKbExperienceService.class));
        var claim = new KbAgentSubmission();
        when(mapper.claim(eq("agent"), eq("PRODUCT"), eq("book-v1"), anyString())).thenAnswer(call -> {
            if (claim.getRequestHash() == null) claim.setRequestHash(call.getArgument(3));
            return 1;
        });
        when(mapper.lock("agent", "PRODUCT", "book-v1")).thenReturn(claim);
        when(mapper.complete("agent", "PRODUCT", "book-v1", 10L)).thenAnswer(call -> {
            claim.setResourceId(10L); return 1;
        });
        KbProduct stored = new KbProduct(); stored.setId(10L);
        when(products.create(any())).thenReturn(stored);
        when(products.get(10L)).thenReturn(stored);
        assertSame(stored, service.saveProduct(request("原版"), "agent"));
        assertSame(stored, service.saveProduct(request("原版"), "agent"));
        assertThrows(ServiceException.class, () -> service.saveProduct(request("不同内容"), "agent"));
        verify(products, times(1)).create(any());
        verify(mapper, times(3)).lock("agent", "PRODUCT", "book-v1");
    }

    @Test
    void lookupIsScopedToCurrentActor() {
        var mapper = mock(KbAgentSubmissionMapper.class);
        var products = mock(IKbProductService.class);
        var service = new KbAgentIngestionServiceImpl(mapper, mock(IKbSourceService.class), products, mock(IKbExperienceService.class));
        when(mapper.findResource("reader", "PRODUCT", "book-v1")).thenReturn(null);
        assertNull(service.findProduct("book-v1", "reader"));
        verify(mapper).findResource("reader", "PRODUCT", "book-v1");
        verifyNoInteractions(products);
    }

    @Test
    void sourceTemplateArchiveIsAnIndependentPartOfProductIdempotency() {
        var mapper = mock(KbAgentSubmissionMapper.class);
        var products = mock(IKbProductService.class);
        var experiences = mock(IKbExperienceService.class);
        var service = new KbAgentIngestionServiceImpl(mapper, mock(IKbSourceService.class), products, experiences);
        var claim = new KbAgentSubmission();
        when(mapper.claim(eq("agent"), eq("PRODUCT"), eq("book-v1"), anyString())).thenAnswer(call -> {
            if (claim.getRequestHash() == null) claim.setRequestHash(call.getArgument(3));
            return 1;
        });
        when(mapper.lock("agent", "PRODUCT", "book-v1")).thenReturn(claim);
        when(mapper.complete("agent", "PRODUCT", "book-v1", 10L)).thenAnswer(call -> {
            claim.setResourceId(10L);
            return 1;
        });
        var stored = new KbProduct();
        stored.setId(10L);
        var archive = archive("c".repeat(64));
        when(experiences.usableVersionForArchive(39L, 66L)).thenReturn(sourceVersion());
        when(products.create(any(), eq(archive))).thenReturn(stored);
        when(products.get(10L)).thenReturn(stored);

        assertSame(stored, service.saveProduct(request(archive), "agent"));
        assertSame(stored, service.saveProduct(request(archive), "agent"));
        var altered = request(archive("d".repeat(64)));
        assertEquals(409, assertThrows(ServiceException.class, () -> service.saveProduct(altered, "agent")).getCode());
        assertEquals(409, assertThrows(ServiceException.class, () -> service.saveProduct(request("原版"), "agent")).getCode());
        verify(experiences).usableVersionForArchive(39L, 66L);
        verify(products).create(any(), eq(archive));
    }

    @Test
    void wrongPublishedDefinitionOrEntryDigestDoesNotCreateAProduct() {
        var mapper = mock(KbAgentSubmissionMapper.class);
        var products = mock(IKbProductService.class);
        var experiences = mock(IKbExperienceService.class);
        var service = new KbAgentIngestionServiceImpl(mapper, mock(IKbSourceService.class), products, experiences);
        var archive = archive("c".repeat(64));
        var claim = new KbAgentSubmission();
        when(mapper.claim(eq("agent"), eq("PRODUCT"), eq("book-v1"), anyString())).thenAnswer(call -> {
            claim.setRequestHash(call.getArgument(3));
            return 1;
        });
        when(mapper.lock("agent", "PRODUCT", "book-v1")).thenReturn(claim);
        var version = sourceVersion();
        when(experiences.usableVersionForArchive(39L, 66L)).thenReturn(version);
        version.setDefinitionHash("e".repeat(64));
        assertEquals(409, assertThrows(ServiceException.class, () -> service.saveProduct(request(archive), "agent")).getCode());

        version.setDefinitionHash(archive.templateRef().definitionHash());
        version.getAssets().get(0).setResourceKey("manifest");
        assertEquals(409, assertThrows(ServiceException.class, () -> service.saveProduct(request(archive), "agent")).getCode());
        verifyNoInteractions(products);
        verify(mapper, never()).complete(any(), any(), any(), any());
    }

    private static KbSourceTemplateArchive archive(String fileSha256) {
        return new KbSourceTemplateArchive(new KbSourceTemplateArchive.TemplateRef("39", "66", 1, "a".repeat(64)),
                "70521", "b".repeat(64), fileSha256, "STUDENT");
    }

    private static KbExperienceVersion sourceVersion() {
        var version = new KbExperienceVersion();
        version.setId(66L);
        version.setExperienceId(39L);
        version.setVersionNo(1);
        version.setStatus("PUBLISHED");
        version.setSchemaVersion("kb-source-template/v1");
        version.setDefinitionHash("a".repeat(64));
        var source = new KbTemplateSource();
        source.setEntryResourceKey("package");
        var definition = new KbTemplateDefinition();
        definition.setSource(source);
        version.setDefinition(definition);
        var asset = new KbLayoutAsset();
        asset.setAssetId(70521L);
        asset.setSha256("b".repeat(64));
        asset.setAssetRole("TEMPLATE_SOURCE");
        asset.setResourceKey("package");
        version.setAssets(List.of(asset));
        return version;
    }

    private KbAgentProductRequest request(KbSourceTemplateArchive archive) {
        return new KbAgentProductRequest("book-v1", request("原版").product(), null, null, null, null, null, null,
                null, archive);
    }

    private KbAgentProductRequest request(String title) {
        KbProduct product = new KbProduct(); product.setTitle(title); product.setAssetId(5L);
        return new KbAgentProductRequest("book-v1", product);
    }
}
