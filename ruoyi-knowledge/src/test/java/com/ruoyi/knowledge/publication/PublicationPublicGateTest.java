package com.ruoyi.knowledge.publication;

import com.ruoyi.knowledge.mapper.PublicationMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.ruoyi.knowledge.mapper.KbAgentSubmissionMapper;
import com.ruoyi.knowledge.mapper.KbQuestionMapper;
import com.ruoyi.knowledge.publication.PublicationModels.*;
import com.ruoyi.knowledge.publication.PublicationRows.*;
import com.ruoyi.knowledge.review.KbPublicationReviewBridge;
import com.ruoyi.knowledge.review.KbReviewGate;
import com.ruoyi.knowledge.review.KbReviewService;
import com.ruoyi.knowledge.storage.IKbAssetService;
import com.ruoyi.knowledge.storage.domain.KbAsset;
import com.ruoyi.knowledge.storage.mapper.KbAssetMapper;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;

class PublicationPublicGateTest {
    @Test void temporaryDependencyFailureDoesNotPermanentlyDisableShare() {
        Fixture f = new Fixture(); when(f.checks.evaluate(eq(f.row), any(PublicationOperation.class), any(Snapshot.class), nullable(Input.class))).thenThrow(new IllegalStateException("temporary"));
        PublicationException error = assertThrows(PublicationException.class, () -> f.publicApi.relations(f.row.shareCode, new RelationQuery()));
        assertEquals(503, error.getCode()); verify(f.mapper, never()).updatePublication(any());
    }
    @Test void provenDependencyChangeRejectsLiveRelationsButKeepsFrozenMaterials() {
        Fixture f = new Fixture(); CheckResult changed = new CheckResult(); changed.status = "PASSED"; changed.dependencyHash = "changed";
        when(f.checks.evaluate(eq(f.row), any(PublicationOperation.class), any(Snapshot.class), nullable(Input.class))).thenReturn(changed);
        assertEquals(404, assertThrows(PublicationException.class, () -> f.publicApi.relations(f.row.shareCode, new RelationQuery())).getCode());
        assertEquals("READY", f.row.shareState); verify(f.mapper, never()).updatePublication(any());
        assertEquals("定稿标题", f.publicApi.get(f.row.shareCode).title());
        verifyNoInteractions(f.assets);
    }
    @Test void preparingShareCannotReadGraphEvenWithOldReadyAsset() {
        Fixture f = new Fixture(); f.row.status = "PREPARING";
        assertEquals(404, assertThrows(PublicationException.class, () -> f.publicApi.get(f.row.shareCode)).getCode());
        verifyNoInteractions(f.checks, f.graph, f.assets);
        verify(f.mapper, never()).publicSaleSnapshot(any(), any(), any());
    }
    @Test void distributionSwitchPreservesSaleStatusAndBlocksAssetAndStateAccess() {
        Fixture f = new Fixture();
        f.properties.setDistributionEnabled(false);
        assertEquals("ON_SALE", f.service.result(f.row).publicationStatus);
        assertNull(f.service.shareUrl(f.row));
        assertEquals(404, assertThrows(PublicationException.class, () -> f.publicApi.get(f.row.shareCode)).getCode());
        assertEquals(404, assertThrows(PublicationException.class, () -> f.publicApi.page(f.row.shareCode)).getCode());
        var links = new PublicationMaterialLinkService(f.service, mock(PublicationMaterialLinkAssets.class));
        assertEquals(404, assertThrows(PublicationException.class, () -> links.page(1L, 3L, "a".repeat(64))).getCode());

        var shares = new PublicationShareService(f.service, null, f.assets, f.properties, null);
        var sales = new PublicationSaleService(f.service, null, null, null, shares);
        var downloads = new PublicationDownloadService(f.service, f.checks, f.assets);
        PublicationSaleRecoveryTest.login("test-owner", java.util.Set.of("knowledge:publication:sale",
                "knowledge:publication:shareRetry", "knowledge:publication:query"));
        try {
            assertEquals(503, assertThrows(PublicationException.class, () -> sales.sale(1L, new Command())).getCode());
            assertEquals(503, assertThrows(PublicationException.class, () -> shares.retry(1L, new Command())).getCode());
            assertEquals(503, assertThrows(PublicationException.class, () -> shares.generate(1L, 3L)).getCode());
            var linkRequest = new PublicationMaterialLinks.Request("development-link", 1L, 1L, "fixture");
            assertEquals(503, assertThrows(PublicationException.class, () -> links.issue(1L, linkRequest)).getCode());
            assertEquals(503, assertThrows(PublicationException.class, () -> downloads.issue(1L)).getCode());
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
        verifyNoInteractions(f.mapper, f.assets);
    }
    @Test void publicHtmlKeepsOnlyScopedProxyImagesAndRemovesExecutableContent() {
        Fixture f = new Fixture();
        String html = f.publicApi.sanitize("<script>alert(1)</script><img data-asset-id='7' src='https://external.invalid/x' onerror='x()'><img data-asset-id='8' src='x'><a href='javascript:alert(1)'>label</a>", f.row, java.util.Set.of(7L));
        assertTrue(html.contains("/public/publications/" + f.row.shareCode + "/assets/7/content?contentVersion=1&amp;scope=RELATION"));
        assertFalse(html.contains("script")); assertFalse(html.contains("onerror")); assertFalse(html.contains("external.invalid"));
        assertFalse(html.contains("assets/8")); assertFalse(html.contains("javascript:"));
    }
    @Test void pageAndMaterialsUseCurrentSaleAndNeverAuditQuestionsOrWalkRelations() {
        Fixture f = new Fixture();
        var archived = new com.ruoyi.knowledge.storage.domain.KbAsset(); archived.setContentType("text/html");
        when(f.assets.requireReady(8L)).thenReturn(archived);
        assertSame(archived, f.publicApi.page(f.row.shareCode));
        assertEquals("定稿标题", f.publicApi.get(f.row.shareCode).title());
        assertNull(f.publicApi.get(f.row.shareCode).relationCounts());
        assertEquals("发售时正文", f.publicApi.materials(f.row.shareCode, "BODY", null, null).text());
        assertEquals(404, assertThrows(PublicationException.class,
                () -> f.publicApi.asset(f.row.shareCode, 987L, 1L)).getCode());
        assertEquals(404, assertThrows(PublicationException.class,
                () -> f.publicApi.asset(f.row.shareCode, 987L, 2L)).getCode());
        verifyNoInteractions(f.checks, f.graph);
        verify(f.mapper, never()).getOperation(any(), any());
        verify(f.mapper, never()).publicRelationCounts(any());
        verify(f.mapper, never()).allowedAssets(any());
        verify(f.assets, never()).requireReady(987L);
        f.row.shareState = "DISABLED";
        assertEquals(404, assertThrows(PublicationException.class, () -> f.publicApi.page(f.row.shareCode)).getCode());
        assertEquals(404, assertThrows(PublicationException.class, () -> f.publicApi.get(f.row.shareCode)).getCode());
    }
    @Test void anonymousReleaseOffersReviewedPdfAndNoQuestionRelations() {
        Fixture f = new Fixture();
        f.properties.setProductDownloadsEnabled(true);
        Snapshot original = f.support.decode(f.op.snapshotJson, Snapshot.class);
        Input input = original.publication();
        input.postTitle = "定稿标题";
        ProductInput product = new ProductInput(); product.productId = 2526L; product.questionListStatus = "UNKNOWN";
        product.expectedQuestionCount = 105; product.evidenceAssetId = 70421L; product.questions = List.of();
        input.products = List.of(product);
        ImageInput image = new ImageInput(); image.assetId = 7L; input.images = List.of(image);
        ShareInput share = new ShareInput(); FileInput file = new FileInput(); file.productId = product.productId;
        file.mappingStatus = "VERIFIED"; file.remoteFileSize = 100L; share.files = List.of(file); input.baiduShares = List.of(share);
        ProductFact fact = new ProductFact(); fact.id = product.productId; fact.assetId = product.evidenceAssetId;
        fact.title = "练习册"; fact.mimeType = "application/pdf";
        KbAsset pdf = new KbAsset(); pdf.setAssetId(fact.assetId); pdf.setContentType(fact.mimeType);
        var reviews = mock(KbReviewService.class); var bridge = mock(KbPublicationReviewBridge.class);
        var questionMapper = mock(KbQuestionMapper.class);
        var checks = new PublicationCheckService(f.service, bridge, questionMapper, reviews);
        when(f.graph.read(f.row)).thenReturn(input);
        when(f.graph.validate(input)).thenReturn(Map.of(product.productId, 100L));
        CheckResult frozen = checks.evaluate(f.row, false);
        assertEquals("PASSED", frozen.status);
        assertEquals(105, product.expectedQuestionCount);
        assertTrue(frozen.items.isEmpty());
        f.op.snapshotJson = f.support.encode(new Snapshot(input, frozen, null, null, new ReleaseFacts(List.of(fact), null)));
        f.op.resultJson = f.support.encode(new OperationResult());
        when(f.assets.requireReady(fact.assetId)).thenReturn(pdf);
        when(f.mapper.relationPage(any())).thenReturn(List.of());

        var gate = new PublicationReadGate(f.service, checks, reviews, bridge);
        var anonymous = new PublicationPublicService(f.service, gate, f.assets, mock(KbAssetMapper.class));
        var query = new RelationQuery(); query.objectType = "QUESTION";
        assertTrue(anonymous.relations(f.row.shareCode, query).rows().isEmpty());
        assertSame(pdf, anonymous.asset(f.row.shareCode, fact.assetId, f.row.contentVersion));
        verifyNoInteractions(reviews, bridge, questionMapper);
    }

    @Test void unrelatedAssetWithExplicitRelationScopeIsRejectedBeforeAudit() {
        Fixture f = new Fixture();
        assertEquals(404, assertThrows(PublicationException.class,
                () -> f.publicApi.asset(f.row.shareCode, 987L, 1L, "RELATION")).getCode());
        verifyNoInteractions(f.checks, f.graph, f.assets);
    }
    @Test void matchingRowStillRequiresSuccessfulSaleForThisEdition() {
        Fixture f = new Fixture();
        when(f.mapper.publicSaleExists(1L, 3L, 1L)).thenReturn(false);
        when(f.mapper.publicSaleSnapshot(1L, 3L, 1L)).thenReturn(null);
        assertEquals(404, assertThrows(PublicationException.class, () -> f.publicApi.page(f.row.shareCode)).getCode());
        assertEquals(404, assertThrows(PublicationException.class, () -> f.publicApi.get(f.row.shareCode)).getCode());
        verifyNoInteractions(f.checks, f.graph, f.assets);
    }
    static class Fixture {
        final PublicationMapper mapper = mock(PublicationMapper.class);
        final PublicationReadGate checks = mock(PublicationReadGate.class);
        final IKbAssetService assets = mock(IKbAssetService.class);
        final PublicationGraph graph = mock(PublicationGraph.class);
        final Publication row = new Publication();
        final PublicationPublicService publicApi;
        final PublicationSupport support;
        final PublicationProperties properties = new PublicationProperties();
        final PublicationService service;
        final PublicationOperation op = new PublicationOperation();
        Fixture() {
            properties.setEnabled(true);
            PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
            when(manager.getTransaction(any(TransactionDefinition.class))).thenReturn(new SimpleTransactionStatus());
            support = new PublicationSupport(manager, new KbReviewGate(), properties);
            service = new PublicationService(mapper, support, graph, mock(KbAgentSubmissionMapper.class));
            row.id = 1L; row.rowVersion = 1L; row.contentVersion = 1L; row.sharedContentVersion = 1L;
            row.status = "ON_SALE"; row.shareState = "READY"; row.shareAssetId = 8L; row.shareContentType = "text/html";
            row.title = "当前行的标题不用于取用"; row.shareCode = "a".repeat(32); row.lastSaleOperationId = 3L;
            when(mapper.byCode(row.shareCode)).thenReturn(row);
            op.id = 3L; op.action = "SALE"; op.status = "SUCCEEDED"; op.contentVersion = 1L;
            CheckResult result = new CheckResult(); result.status = "PASSED"; result.dependencyHash = "original";
            Input input = new Input(); input.title = "定稿标题"; input.postBody = "发售时正文";
            input.images = java.util.List.of(); input.products = java.util.List.of(); input.baiduShares = java.util.List.of();
            op.snapshotJson = support.encode(new Snapshot(input, result));
            when(mapper.publicSaleExists(1L, 3L, 1L)).thenReturn(true);
            when(mapper.publicSaleSnapshot(1L, 3L, 1L)).thenAnswer(call -> op.snapshotJson);
            when(mapper.getOperation(1L, 3L)).thenReturn(op);
            publicApi = new PublicationPublicService(service, checks, assets, mock(KbAssetMapper.class));
        }
    }
}
