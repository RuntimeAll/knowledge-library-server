package com.ruoyi.knowledge.publication;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.alibaba.fastjson2.JSON;
import com.ruoyi.knowledge.catalog.KbCatalogProfile;
import com.ruoyi.knowledge.domain.KbProduct;
import com.ruoyi.knowledge.domain.KbQuestion;
import com.ruoyi.knowledge.mapper.KbAgentSubmissionMapper;
import com.ruoyi.knowledge.mapper.KbCatalogMapper;
import com.ruoyi.knowledge.mapper.KbProductMapper;
import com.ruoyi.knowledge.mapper.KbQuestionMapper;
import com.ruoyi.knowledge.mapper.PublicationMapper;
import com.ruoyi.knowledge.publication.PublicationModels.*;
import com.ruoyi.knowledge.publication.PublicationRosterFreeze.*;
import com.ruoyi.knowledge.publication.PublicationRows.*;
import com.ruoyi.knowledge.review.KbReviewGate;
import com.ruoyi.knowledge.review.KbReviewLedger;
import com.ruoyi.knowledge.review.KbReviewService;
import com.ruoyi.knowledge.review.ReviewModels.ApprovalEvidence;
import com.ruoyi.knowledge.service.IKbProductService;
import com.ruoyi.knowledge.storage.IKbAssetService;
import com.ruoyi.knowledge.storage.domain.KbAsset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

class PublicationRosterFreezeTest {
    private static final String STEM = "1".repeat(64);
    private static final String REVIEW = "2".repeat(64);
    private static final String PDF = "3".repeat(64);
    private static final String ROSTER = "4".repeat(64);
    private static final String IMAGE = "5".repeat(64);
    private static final String CONTENT = KbReviewLedger.hash(JSON.toJSONBytes(List.of("reviewed", List.of())));

    @AfterEach void signOut() { SecurityContextHolder.clearContext(); }

    @Test void freezesRealPositionsAndCreatesNewSaleWithoutChangingReleaseAssets() {
        var f = new Fixture();
        var result = f.freeze.freeze(f.row.id, f.request);
        assertEquals("3", result.contentVersion());
        assertEquals("https://example.test/p/original", result.shareUrl());
        assertEquals(1, result.frozenPositionCount());
        assertEquals("ON_SALE", f.row.status);
        assertEquals("READY", f.row.shareState);
        assertEquals(90L, f.row.shareAssetId);
        assertEquals(3L, f.row.sharedContentVersion);
        verify(f.productMapper).completeQuestionRoster(f.product);
        verify(f.productMapper).markQuestionRosterDeclared(3L, "owner");
        verify(f.catalogMapper).insertProductQuestion(eq(3L), argThat(ref ->
                ref.getQuestionId().equals(41L) && ref.getQuestionRowVersion().equals(5L)
                        && ref.getStemHash().equals(STEM) && ref.getSeq().equals(1)));
        verify(f.graph).freezeRosters(eq(f.row.id), argThat(products ->
                products.get(0).questions.get(0).observedContentHash.equals(CONTENT)));
        assertEquals(f.originalSaleSnapshot, f.operations.get("original-sale").snapshotJson);
        var sale = f.operations.get(f.request.operationKey() + ":sale");
        assertEquals("SUCCEEDED", sale.status);
        assertEquals(11L, sale.parentOperationId);
        assertEquals("existing-approval", f.support.decode(sale.resultJson, OperationResult.class)
                .questionResults.get(0).approvalOperationId());
        assertEquals(result, f.freeze.freeze(f.row.id, f.request));
        verify(f.mapper, times(1)).updatePublication(f.row);
    }

    @Test void staleQuestionVersionLeavesTheExistingSaleIntact() {
        var f = new Fixture();
        f.question.setRowVersion(6L);
        assertThrows(PublicationException.class, () -> f.freeze.freeze(f.row.id, f.request));
        verify(f.productMapper, never()).completeQuestionRoster(any());
        verify(f.mapper, never()).updatePublication(any());
        verify(f.tx).rollback(any());
        assertEquals(2L, f.row.contentVersion);
        assertEquals(11L, f.row.lastSaleOperationId);
    }

    @Test void aDifferentReviewedAssetOrIneligibleQuestionCannotProduceAReceipt() {
        var mismatched = new Fixture();
        when(mismatched.assets.requireReady(52L)).thenReturn(asset(52L, "image/png", PDF));
        assertThrows(PublicationException.class, () -> mismatched.freeze.freeze(mismatched.row.id, mismatched.request));
        verify(mismatched.mapper, never()).insertPublicationOperation(any());

        var unqualified = new Fixture();
        doThrow(new IllegalStateException("question is unqualified")).when(unqualified.reviews).assertUsable(List.of(41L));
        assertThrows(IllegalStateException.class, () -> unqualified.freeze.freeze(unqualified.row.id, unqualified.request));
        verify(unqualified.mapper, never()).insertPublicationOperation(any());
    }

    private static KbAsset asset(long id, String mime, String hash) {
        var asset = new KbAsset();
        asset.setAssetId(id);
        asset.setContentType(mime);
        asset.setSha256(hash);
        asset.setFileSize(1024L);
        return asset;
    }

    private static class Fixture {
        final PublicationMapper mapper = mock(PublicationMapper.class);
        final KbProductMapper productMapper = mock(KbProductMapper.class);
        final KbCatalogMapper catalogMapper = mock(KbCatalogMapper.class);
        final KbQuestionMapper questionMapper = mock(KbQuestionMapper.class);
        final KbReviewService reviews = mock(KbReviewService.class);
        final PublicationCheckService checks = mock(PublicationCheckService.class);
        final IKbProductService productService = mock(IKbProductService.class);
        final IKbAssetService assets = mock(IKbAssetService.class);
        final PlatformTransactionManager tx = mock(PlatformTransactionManager.class);
        final PublicationGraph graph = mock(PublicationGraph.class);
        final Map<String, PublicationOperation> operations = new HashMap<>();
        final Publication row = new Publication();
        final KbQuestion question = new KbQuestion();
        final KbProduct product = new KbProduct();
        final PublicationSupport support;
        final PublicationRosterFreeze freeze;
        final Request request;
        final String originalSaleSnapshot;

        Fixture() {
            PublicationSaleRecoveryTest.login("owner", Set.of("knowledge:publication:query",
                    "knowledge:publication:edit", "knowledge:publication:check", "knowledge:publication:sale",
                    "knowledge:product:edit"));
            var flags = new PublicationProperties();
            flags.setEnabled(true);
            flags.setPublicBaseUrl("https://example.test");
            support = new PublicationSupport(tx, new KbReviewGate(), flags);
            var service = new PublicationService(mapper, support, graph, mock(KbAgentSubmissionMapper.class));
            freeze = new PublicationRosterFreeze(service, checks, reviews, productMapper, catalogMapper,
                    questionMapper, productService, assets);
            when(tx.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
            row.id = 1L; row.rowVersion = 8L; row.contentVersion = 2L; row.sharedContentVersion = 2L;
            row.status = "ON_SALE"; row.createBy = "owner"; row.lastSaleOperationId = 11L;
            row.shareState = "READY"; row.shareContentType = "text/html"; row.shareAssetId = 90L; row.shareCode = "original";
            when(mapper.get(row.id)).thenReturn(row);
            when(mapper.lock(row.id)).thenReturn(row);
            when(mapper.operation(eq(row.id), anyString())).thenAnswer(i -> operations.get(i.getArgument(1)));
            when(mapper.insertPublicationOperation(any())).thenAnswer(i -> {
                PublicationOperation operation = i.getArgument(0);
                operation.id = 20L + operations.size();
                operations.put(operation.operationKey, operation);
                return 1;
            });
            when(mapper.updatePublicationOperation(any())).thenReturn(1);
            when(mapper.updatePublication(any())).thenReturn(1);
            when(mapper.insertPublicationCheck(any())).thenAnswer(i -> {
                i.<PublicationCheck>getArgument(0).id = 25L;
                return 1;
            });
            when(mapper.updatePublicationCheck(any())).thenReturn(1);
            when(assets.requireReady(90L)).thenReturn(asset(90L, "text/html", IMAGE));
            when(assets.requireReady(51L)).thenReturn(asset(51L, "application/pdf", PDF));
            when(assets.requireReady(52L)).thenReturn(asset(52L, "image/png", IMAGE));

            var image = new ImageInput(); image.assetId = 52L;
            var edition = new ProductInput(); edition.productId = 3L; edition.questionListStatus = "UNKNOWN";
            edition.note = "PDF 核验 " + REVIEW; edition.expectedQuestionCount = 1;
            edition.evidenceAssetId = 51L; edition.questions = List.of();
            var input = new Input();
            input.products = List.of(edition); input.images = List.of(image);
            input.baiduShares = List.of(); input.referenceSources = List.of();
            when(graph.read(row)).thenReturn(input);
            question.setId(41L); question.setRowVersion(5L); question.setStemHash(STEM); question.setSubject("MATH");
            when(questionMapper.selectById(41L)).thenReturn(question);
            product.setId(3L); product.setRowVersion(0L); product.setVersionNo(3); product.setAssetId(51L);
            product.setSnapshotJson("{\"schemaVersion\":\"kb-product-snapshot/v2\",\"profile\":{},\"questionRefs\":[]}");
            var profile = new KbCatalogProfile();
            profile.setSubject("MATH"); profile.setCatalogStatus("READY"); profile.setProvenanceStatus("UNKNOWN");
            product.setProfile(profile); product.setQuestionRefs(List.of());
            when(productMapper.lockById(3L)).thenReturn(product);
            when(productService.get(3L)).thenReturn(product);
            when(productMapper.completeQuestionRoster(product)).thenReturn(1);
            when(productMapper.markQuestionRosterDeclared(3L, "owner")).thenReturn(1);
            when(catalogMapper.insertProductQuestion(eq(3L), any())).thenReturn(1);

            var previous = new PublicationOperation(); previous.id = 11L; previous.operationKey = "original-sale";
            previous.action = "SALE"; previous.status = "SUCCEEDED"; previous.contentVersion = row.contentVersion;
            previous.publicationId = row.id;
            var oldCheck = new CheckResult(); oldCheck.status = "PASSED";
            originalSaleSnapshot = support.encode(new Snapshot(input, oldCheck));
            previous.snapshotJson = originalSaleSnapshot;
            operations.put(previous.operationKey, previous);
            when(mapper.getOperation(row.id, 11L)).thenReturn(previous);
            var generation = new PublicationOperation(); generation.id = 12L; generation.operationKey = "generate:11";
            generation.action = "GENERATE_LINK"; generation.status = "SUCCEEDED"; generation.publicationId = row.id;
            generation.contentVersion = row.contentVersion; generation.parentOperationId = previous.id;
            operations.put(generation.operationKey, generation);

            var q = new QuestionCheck(); q.questionId = 41L; q.observedRowVersion = 5L; q.contentHash = CONTENT;
            var check = new CheckResult(); check.status = "PASSED"; check.items = new ArrayList<>(List.of(q));
            when(checks.evaluate(row, input, false)).thenReturn(check);
            when(reviews.freezeApprovals(List.of(41L))).thenReturn(Map.of(41L, new ApprovalEvidence(
                    "existing-approval", "41", "5", "reviewed", "formal-policy", "reviewer", null,
                    null, List.of(), List.of())));
            request = new Request("finish-roster", 8L, 2L, 11L, "独立复核题单",
                    List.of(new AssetProof(52L, IMAGE)),
                    List.of(new ProductRoster(3L, 3L, 0L, new AssetProof(51L, PDF), REVIEW, ROSTER,
                            List.of(new Position(1, 41L, 5L, STEM, CONTENT, "练习页1第1题", "答案页2第1题")))));
        }
    }
}
