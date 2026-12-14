package com.ruoyi.knowledge.publication;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.ruoyi.knowledge.mapper.KbAgentSubmissionMapper;
import com.ruoyi.knowledge.mapper.PublicationMapper;
import com.ruoyi.knowledge.publication.PublicationMaterialLinks.*;
import com.ruoyi.knowledge.publication.PublicationModels.*;
import com.ruoyi.knowledge.publication.PublicationRows.*;
import com.ruoyi.knowledge.review.KbPublicationReviewBridge;
import com.ruoyi.knowledge.review.KbReviewGate;
import com.ruoyi.knowledge.review.KbReviewService;
import com.ruoyi.knowledge.storage.IKbAssetService;
import com.ruoyi.knowledge.storage.domain.KbAsset;
import com.ruoyi.knowledge.storage.mapper.KbAssetMapper;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;

class PublicationMaterialLinkTest {
    @AfterEach void logout() { SecurityContextHolder.clearContext(); }

    @Test void sellsWithDeferredCatalogAndDoesNotChangeStrictSaleOrRevealTokenInOpReceipt() {
        var f = new Fixture();
        var checkService = mock(PublicationCheckService.class);
        var approval = mock(KbPublicationReviewBridge.class);
        var review = mock(KbReviewService.class);
        var strict = new PublicationSaleService(f.publications, checkService, approval, review, mock(PublicationShareService.class));
        var failedCheck = new PublicationCheck();
        failedCheck.status = "BLOCKED";
        failedCheck.contentVersion = 1L;
        when(f.mapper.getCheck(7L, 44L)).thenReturn(failedCheck);
        var cmd = new Command();
        cmd.operationKey = "strict-sale";
        cmd.expectedRowVersion = 0L;
        cmd.contentVersion = 1L;
        cmd.checkId = 44L;
        cmd.reason = "already reviewed";
        assertEquals("CHECK_STALE", assertThrows(PublicationException.class,
                () -> strict.sale(7L, cmd)).getDetail().errorCode());
        Link published = f.links.issue(7L, f.command("issue"));
        assertTrue(published.active());
        assertEquals("ON_SALE", published.saleStatus());
        assertEquals("EXPEDITED", published.saleMode());
        assertEquals(List.of(new DeferredWork("QUESTION_CATALOG_REVIEW", "PENDING", "补齐成品题单并完成题目独立审核")),
                published.deferredWork());
        assertEquals("PREPARING", f.row.status);
        assertEquals(0L, f.row.rowVersion);
        assertEquals("BLOCKED", failedCheck.status);
        assertTrue(f.links.page(7L, f.id(published), f.token(published)).questionCatalogPending());
        assertEquals(11L, f.links.asset(7L, f.id(published), f.token(published), 11L).getAssetId());
        assertEquals(List.of("1.pdf", "2.pdf", "3.pdf"), f.links.page(7L, f.id(published), f.token(published))
                .material().selection().baidu().get(0).files().stream().map(BaiduFile::name).toList());
        assertEquals(404, assertThrows(PublicationException.class,
                () -> f.links.asset(7L, f.id(published), f.token(published), 99L)).getCode());
        assertEquals(404, assertThrows(PublicationException.class,
                () -> f.links.asset(7L, f.id(published), "a".repeat(64), 11L)).getCode());
        assertFalse(f.publications.support.encode(f.publications.operation(7L, "issue")).contains(f.token(published)));
        assertEquals(published, f.links.get(7L));
        assertEquals(published, f.links.issue(7L, f.command("issue")));
        assertEquals(published, f.links.issue(7L, f.command("repeat-with-new-key")));
        assertEquals(2, f.operations.size());
        verify(f.assets, times(4)).openContent(anyLong());
        verifyNoInteractions(approval, review, checkService);
        verify(f.mapper, never()).updatePublication(any());
    }

    @Test void rejectsIncompleteBaiduOrCorruptOriginalBeforeIssuingAnyLink() {
        var f = new Fixture();
        f.files.get(0).mappingStatus = "PENDING";
        assertEquals("MATERIAL_LINK_BLOCKED", assertThrows(PublicationException.class,
                () -> f.links.issue(7L, f.command("issue"))).getDetail().errorCode());
        f.files.get(0).mappingStatus = "VERIFIED";
        f.files.get(0).remoteFileSize = 999L;
        assertEquals(422, assertThrows(PublicationException.class, () -> f.links.issue(7L, f.command("issue"))).getCode());
        f.files.get(0).remoteFileSize = f.ready.get(11L).getFileSize();
        f.share.shareUrl = "https://evil.example/s/not-baidu";
        assertEquals(422, assertThrows(PublicationException.class, () -> f.links.issue(7L, f.command("issue"))).getCode());
        verifyNoInteractions(f.assets);
        f.share.shareUrl = "https://pan.baidu.com/s/actualExample";
        when(f.assets.openContent(11L)).thenReturn(new ByteArrayInputStream("not the original".getBytes(StandardCharsets.UTF_8)));
        assertEquals("MATERIAL_LINK_CHANGED", assertThrows(PublicationException.class,
                () -> f.links.issue(7L, f.command("issue"))).getDetail().errorCode());
        assertTrue(f.operations.isEmpty());
    }

    @Test void catalogVersionUpdatesAndNormalSaleKeepLinkButSiblingAssetChangeShutsAllUrls() {
        var f = new Fixture();
        Link published = f.links.issue(7L, f.command("issue"));
        f.row.rowVersion = 1L;
        f.row.contentVersion = 2L;
        assertTrue(f.links.get(7L).active());
        assertEquals(published.url(), f.links.get(7L).url());

        f.row.status = "ON_SALE";
        assertTrue(f.links.get(7L).deferredWork().isEmpty());
        assertFalse(f.links.page(7L, f.id(published), f.token(published)).questionCatalogPending());
        f.ready.get(12L).setStatus("FAILED");
        assertFalse(f.links.get(7L).active());
        assertEquals(404, assertThrows(PublicationException.class,
                () -> f.links.asset(7L, f.id(published), f.token(published), 11L)).getCode());
    }

    @Test void catalogueOnlyProductVersionChangeKeepsOriginalLinkButFileChangeInvalidatesIt() {
        var f = new Fixture();
        Link published = f.links.issue(7L, f.command("issue"));
        Long operation = f.id(published);
        String token = f.token(published);
        var originalView = f.links.view(7L, operation, token);

        f.productFacts.get(0).rowVersion = 2L;
        assertEquals(published, f.links.get(7L));
        assertEquals(originalView, f.links.view(7L, operation, token));
        assertEquals(11L, f.links.asset(7L, operation, token, 11L).getAssetId());
        assertEquals(published, f.links.issue(7L, f.command("issue")));
        assertEquals(published, f.links.issue(7L, f.command("catalogue-recheck")));
        assertEquals(2, f.operations.size());
        verify(f.assets, times(4)).openContent(anyLong());
        verify(f.mapper, never()).invalidateMaterialLinks(anyLong(), anyString());

        f.ready.get(11L).setObjectKey("fixtures/replaced-11");
        assertFalse(f.links.get(7L).active());
        assertEquals(404, assertThrows(PublicationException.class, () -> f.links.view(7L, operation, token)).getCode());
        assertEquals(404,
                assertThrows(PublicationException.class, () -> f.links.asset(7L, operation, token, 11L)).getCode());
    }

    @Test void commonPageReadsFreezeTheSignVersionAndNeverExposeUnselectedAssets() {
        var f = new Fixture();
        f.row.topicKeywordsJson = "[\"七上\"]";
        f.row.postBody = "正文\n\n#七上";
        f.row.listingDescription = "商品说明";
        Link published = f.links.issue(7L, f.command("issue"));
        Long operation = f.id(published);
        String token = f.token(published);
        var before = f.links.view(7L, operation, token);
        assertEquals("1", before.contentVersion());
        assertEquals("ON_SALE", before.status());
        assertEquals("标题", before.postTitle());
        assertEquals(List.of("七上"), before.topicKeywords());
        assertNull(before.shareCode());
        assertNull(before.relationCounts());
        assertEquals(List.of("11", "12", "13"), before.products().stream().map(PublicProduct::assetId).toList());
        assertTrue(before.products().get(0).contentUrl().endsWith("/" + token + "/assets/11"));
        assertEquals(List.of("1.pdf", "2.pdf", "3.pdf"), before.baiduShares().get(0).files().stream()
                .map(PublicFile::remoteFileName).toList());
        assertEquals(f.row.postBody, f.links.materials(7L, operation, token, "BODY", null, null).text());
        assertEquals("标题", f.links.materials(7L, operation, token, "TITLE", null, null).text());
        assertEquals("商品说明", f.links.materials(7L, operation, token, "LISTING_DESCRIPTION", null, null).text());
        assertTrue(f.links.materials(7L, operation, token, "BAIDU", null, null).text().contains("提取码：test"));
        var image = f.links.materials(7L, operation, token, "IMAGES", "ONE", 14L);
        assertEquals(List.of("14"), image.images().stream().map(PublicImage::assetId).toList());
        assertEquals(404, assertThrows(PublicationException.class,
                () -> f.links.materials(7L, operation, token, "IMAGES", "ONE", 11L)).getCode());
        assertEquals(404, assertThrows(PublicationException.class,
                () -> f.links.view(7L, operation, "a".repeat(64))).getCode());
        assertEquals(400, assertThrows(PublicationException.class,
                () -> f.links.materials(7L, operation, token, "IMAGES", "ONE", null)).getCode());

        f.row.rowVersion = 1L;
        f.row.contentVersion = 2L;
        assertEquals(before, f.links.view(7L, operation, token));
        assertEquals("1", f.links.materials(7L, operation, token, "IMAGES", "ALL", null).contentVersion());
    }

    @Test void revokeRetryNeverTouchesAReplacementAndLinksCannotCrossOwners() {
        var f = new Fixture();
        Link published = f.links.issue(7L, f.command("issue"));
        var revoke = new RevokeRequest("revoke", 0L, 1L, "撤回本取用地址", f.id(published));
        assertFalse(f.links.revoke(7L, revoke).active());
        assertEquals(404, assertThrows(PublicationException.class,
                () -> f.links.page(7L, f.id(published), f.token(published))).getCode());
        assertFalse(f.links.issue(7L, f.command("issue")).active());
        Link replacement = f.links.issue(7L, f.command("publish-replacement"));
        assertNotEquals(published.url(), replacement.url());
        assertFalse(f.links.revoke(7L, revoke).active());
        assertEquals(replacement, f.links.get(7L));
        PublicationSaleRecoveryTest.login("other", f.permissions);
        assertEquals(403, assertThrows(PublicationException.class, () -> f.links.get(7L)).getCode());
        assertEquals(403, assertThrows(PublicationException.class, () -> f.links.issue(7L, f.command("new"))).getCode());
    }

    @Test void deleteAndRestoreDoNotResurrectPreviouslySharedMaterial() {
        var f = new Fixture();
        Link published = f.links.issue(7L, f.command("issue"));
        var cmd = new Command();
        cmd.operationKey = "delete";
        cmd.reason = "指定资料不再使用";
        cmd.expectedRowVersion = 0L;
        cmd.contentVersion = 1L;
        f.publications.state(7L, cmd, "DELETE");
        assertEquals("DELETED", f.row.status);
        cmd.operationKey = "restore";
        cmd.expectedRowVersion = f.row.rowVersion;
        f.publications.state(7L, cmd, "RESTORE");
        assertEquals("PREPARING", f.row.status);
        assertEquals(404, assertThrows(PublicationException.class,
                () -> f.links.page(7L, f.id(published), f.token(published))).getCode());
    }

    private static class Fixture {
        final Set<String> permissions = Set.of("knowledge:publication:query", "knowledge:publication:sale",
                "knowledge:publication:remove", "knowledge:publication:restore");
        final PublicationMapper mapper = mock(PublicationMapper.class);
        final IKbAssetService assets = mock(IKbAssetService.class);
        final KbAssetMapper assetMapper = mock(KbAssetMapper.class);
        final Publication row = new Publication();
        final List<PublicationBaiduFile> files = new ArrayList<>();
        final PublicationBaiduShare share = new PublicationBaiduShare();
        final List<ProductFact> productFacts = new ArrayList<>();
        final Map<Long, KbAsset> ready = new HashMap<>();
        final Map<String, PublicationOperation> operations = new HashMap<>();
        final PublicationService publications;
        final PublicationMaterialLinkService links;

        Fixture() {
            PublicationSaleRecoveryTest.login("owner", permissions);
            var properties = new PublicationProperties();
            properties.setEnabled(true);
            properties.setPublicBaseUrl("https://share.example");
            PlatformTransactionManager tx = mock(PlatformTransactionManager.class);
            when(tx.getTransaction(any(TransactionDefinition.class))).thenReturn(new SimpleTransactionStatus());
            var support = new PublicationSupport(tx, new KbReviewGate(), properties);
            var graph = mock(PublicationGraph.class);
            when(graph.read(row)).thenReturn(new Input());
            publications = new PublicationService(mapper, support, graph, mock(KbAgentSubmissionMapper.class));
            links = new PublicationMaterialLinkService(publications, new PublicationMaterialLinkAssets(mapper, assetMapper, assets));
            row.id = 7L;
            row.title = "三份 PDF";
            row.postTitle = "标题";
            row.postBody = "正文";
            row.rowVersion = 0L;
            row.contentVersion = 1L;
            row.status = "PREPARING";
            row.shareState = "NOT_CREATED";
            row.createBy = "owner";
            when(mapper.get(7L)).thenReturn(row);
            when(mapper.lock(7L)).thenReturn(row);
            when(mapper.operation(eq(7L), anyString())).thenAnswer(i -> operations.get(i.getArgument(1)));
            when(mapper.getOperation(eq(7L), anyLong())).thenAnswer(i -> operations.values().stream()
                    .filter(op -> op.id.equals(i.getArgument(1))).findFirst().orElse(null));
            when(mapper.activeMaterialLink(7L)).thenAnswer(i -> operations.values().stream()
                    .filter(op -> PublicationMaterialLinkService.ISSUE.equals(op.action) && "SUCCEEDED".equals(op.status))
                    .findFirst().orElse(null));
            when(mapper.insertPublicationOperation(any())).thenAnswer(i -> {
                PublicationOperation op = i.getArgument(0);
                op.id = 100L + operations.size();
                operations.put(op.operationKey, op);
                return 1;
            });
            when(mapper.updatePublicationOperation(any())).thenReturn(1);
            when(mapper.updatePublication(any())).thenReturn(1);
            when(mapper.invalidateMaterialLinks(eq(7L), anyString())).thenAnswer(i -> {
                operations.values().stream().filter(op -> PublicationMaterialLinkService.ISSUE.equals(op.action))
                        .forEach(op -> op.status = "REVOKED");
                return 1;
            });
            fixtureAssets();
        }

        private void fixtureAssets() {
            var products = new ArrayList<PublicationProduct>();
            for (int n = 1; n <= 3; n++) {
                long assetId = 10 + n;
                var kbAsset = fixtureAsset(assetId, "application/pdf", ("%PDF-1.7\nsynthetic" + n).getBytes(StandardCharsets.US_ASCII));
                var product = new PublicationProduct();
                product.id = 20L + n;
                product.productId = 30L + n;
                product.sortOrder = n;
                products.add(product);
                var fact = new ProductFact();
                fact.id = product.productId;
                fact.title = "成品 #" + n;
                fact.rowVersion = 1L;
                fact.assetId = assetId;
                fact.sha256 = kbAsset.getSha256();
                productFacts.add(fact);
                var mapping = new PublicationBaiduFile();
                mapping.baiduShareId = 10L;
                mapping.publicationProductId = product.id;
                mapping.remoteFileSize = kbAsset.getFileSize();
                mapping.remoteFileName = n + ".pdf";
                mapping.remoteFileId = "" + (123 + n);
                mapping.mappingStatus = "VERIFIED";
                mapping.verificationNote = "download with matching hash";
                files.add(mapping);
            }
            when(mapper.products(7L)).thenReturn(products);
            when(mapper.productFacts(anyList())).thenAnswer(i -> {
                List<Long> ids = i.getArgument(0);
                return productFacts.stream().filter(f -> ids.contains(f.id)).toList();
            });
            fixtureAsset(14L, "image/jpeg", new byte[]{(byte) 0xff, (byte) 0xd8, (byte) 0xff, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0});
            PublicationImage image = new PublicationImage();
            image.assetId = 14L;
            image.sortOrder = 1;
            when(mapper.images(7L)).thenReturn(List.of(image));
            when(assetMapper.selectByIds(anyList())).thenAnswer(i -> {
                List<Long> ids = i.getArgument(0);
                return ids.stream().map(ready::get).toList();
            });
            when(assetMapper.selectById(anyLong())).thenAnswer(i -> ready.get((Long) i.getArgument(0)));
            share.id = 10L;
            share.shareUrl = "https://pan.baidu.com/s/actualExample";
            share.extractionCode = "test";
            share.sortOrder = 1;
            when(mapper.shares(7L)).thenReturn(List.of(share));
            when(mapper.files(7L)).thenReturn(files);
        }

        private KbAsset fixtureAsset(long id, String mime, byte[] bytes) {
            var asset = new KbAsset();
            asset.setAssetId(id);
            asset.setPurpose("PRODUCT_ORIGINAL");
            asset.setStatus("READY");
            asset.setOriginalName(id + ("application/pdf".equals(mime) ? ".pdf" : ".jpg"));
            asset.setContentType(mime);
            asset.setBucketName("private");
            asset.setObjectKey("fixtures/" + id);
            asset.setFileSize((long) bytes.length);
            try { asset.setSha256(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))); }
            catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
            ready.put(id, asset);
            when(assets.openContent(id)).thenAnswer(i -> new ByteArrayInputStream(bytes));
            return asset;
        }

        Request command(String key) { return new Request(key, row.rowVersion, row.contentVersion, "验过同版实件"); }
        Long id(Link link) { return Long.valueOf(link.operationId()); }
        String token(Link link) { return link.url().substring(link.url().lastIndexOf('/') + 1); }
    }
}
