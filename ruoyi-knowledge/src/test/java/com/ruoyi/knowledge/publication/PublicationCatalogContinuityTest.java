package com.ruoyi.knowledge.publication;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.alibaba.fastjson2.JSON;
import com.ruoyi.knowledge.domain.KbOutline;
import com.ruoyi.knowledge.domain.KbOutlineNode;
import com.ruoyi.knowledge.mapper.KbAgentSubmissionMapper;
import com.ruoyi.knowledge.mapper.KbOutlineMapper;
import com.ruoyi.knowledge.mapper.KbOutlineNodeMapper;
import com.ruoyi.knowledge.mapper.PublicationMapper;
import com.ruoyi.knowledge.publication.PublicationCatalogContinuity.Begin;
import com.ruoyi.knowledge.publication.PublicationCatalogContinuity.Complete;
import com.ruoyi.knowledge.publication.PublicationModels.*;
import com.ruoyi.knowledge.publication.PublicationRows.Publication;
import com.ruoyi.knowledge.publication.PublicationRows.PublicationOperation;
import com.ruoyi.knowledge.review.KbPublicationReviewBridge;
import com.ruoyi.knowledge.review.KbReviewGate;
import com.ruoyi.knowledge.review.KbReviewLedger;
import com.ruoyi.knowledge.review.KbReviewService;
import com.ruoyi.knowledge.review.ReviewModels.ApprovalEvidence;
import com.ruoyi.knowledge.review.ReviewModels.Evidence;
import com.ruoyi.knowledge.review.ReviewModels.Fact;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

class PublicationCatalogContinuityTest {
    @BeforeEach void signIn() {
        PublicationSaleRecoveryTest.login("owner",
                Set.of("knowledge:publication:check", "knowledge:publication:sale"));
    }

    @AfterEach void signOut() { SecurityContextHolder.clearContext(); }

    @Test void exactCatalogRemapKeepsOriginalSaleAndRequiresTheNewCurrentApproval() {
        Fixture f = new Fixture();
        var baseline = f.continuity.begin(f.row.id, f.begin);
        assertEquals(baseline, f.continuity.begin(f.row.id, f.begin));
        f.moved = true;
        assertFalse(f.isCurrent());
        var command = new Complete("finish-remap", Long.valueOf(baseline.operationId()));
        var receipt = f.continuity.complete(f.row.id, command);
        assertEquals("CATALOG_CONTINUITY", receipt.action());
        assertEquals(baseline.saleOperationId(), receipt.saleOperationId());
        assertEquals(receipt, f.continuity.complete(f.row.id, command));
        assertTrue(f.isCurrent());
        assertEquals(f.originalSnapshot, f.sale.snapshotJson);
        verify(f.mapper, never()).updatePublication(any());
        verify(f.mapper, never()).updatePublicationOperation(any());

        when(f.reviews.unavailableIds(List.of(41L))).thenReturn(List.of(41L));
        assertFalse(f.isCurrent(), "a revoked or ineligible current question must stop serving live");
        when(f.reviews.unavailableIds(List.of(41L))).thenReturn(List.of());
        f.media = "different-object";
        assertFalse(f.isCurrent(), "catalog continuity cannot authorize a changed media object");
        f.media = "same-stored-object";
        f.dependencyDigest = "other-metadata-change";
        assertFalse(f.isCurrent(), "the confirmation only covers the exact accepted dependency state");
    }

    @Test void aContentOrSourceChangeCannotBeConfirmedAsACatalogRemap() {
        Fixture f = new Fixture();
        long baseline = Long.parseLong(f.continuity.begin(f.row.id, f.begin).operationId());
        f.moved = true;
        f.contentHash = "new-teaching-content";
        assertThrows(PublicationException.class,
                () -> f.continuity.complete(f.row.id, new Complete("finish-remap", baseline)));
        f.contentHash = "same-teaching-content";
        f.sourceAsset = "different-file";
        assertThrows(PublicationException.class,
                () -> f.continuity.complete(f.row.id, new Complete("finish-remap", baseline)));
        f.sourceAsset = "same-file";
        f.pointMeaning = "other-point-description";
        assertThrows(PublicationException.class,
                () -> f.continuity.complete(f.row.id, new Complete("finish-remap", baseline)));
        f.pointMeaning = "original-definition";
        f.targetChapter = "明显不同的章节";
        assertThrows(PublicationException.class,
                () -> f.continuity.complete(f.row.id, new Complete("finish-remap", baseline)));
        assertFalse(f.isCurrent());
    }

    @Test void confirmingAnotherEditionOrIncompleteChapterMapFails() {
        Fixture f = new Fixture();
        assertFalse(PublicationCatalogContinuity.sameEdition("2012版", "ISBN978-7-107-25354-6",
                "2012版", "ISBN978-0-000-00000-2"));
        var wrong = new Begin("bad-baseline", 3L, 2L, 75L, 82L, Map.of("7501", "8201", "7502", "8202"), "目录证据");
        assertThrows(PublicationException.class, () -> f.continuity.begin(f.row.id, wrong));
        verify(f.mapper, never()).insertPublicationOperation(any());
    }

    @Test void aNewSystemReceiptCanKeepContinuityButChangedLineageCannot() {
        var frozenBinding = new Evidence("BINDING", "original binding", "original hash");
        var originalReceipt = new Evidence("AUTO_BATCH", "old batch", "old digest");
        var updatedReceipt = new Evidence("AUTO_BATCH", "new batch", "new digest");
        var baseline = basis("PRD010-QUALITY-1", List.of(frozenBinding, originalReceipt));
        assertTrue(PublicationCatalogContinuity.sameBasis(baseline,
                basis("PRD109-AUTO-QUALITY-1", List.of(frozenBinding, updatedReceipt))));
        assertFalse(PublicationCatalogContinuity.sameBasis(baseline,
                basis("PRD109-AUTO-QUALITY-1", List.of(updatedReceipt))));
    }

    private static PublicationCatalogContinuity.Basis basis(String policy, List<Evidence> evidence) {
        var anchor = new PublicationCatalogContinuity.Anchor("content", policy, List.of("fact"), null, evidence);
        return new PublicationCatalogContinuity.Basis("input", List.of(), List.of(), List.of(), List.of(),
                "media", Map.of(42L, anchor));
    }

    private static class Fixture {
        final PublicationMapper mapper = mock(PublicationMapper.class);
        final KbOutlineMapper outlines = mock(KbOutlineMapper.class);
        final KbOutlineNodeMapper chapters = mock(KbOutlineNodeMapper.class);
        final KbReviewService reviews = mock(KbReviewService.class);
        final PublicationCheckService checks = mock(PublicationCheckService.class);
        final Publication row = new Publication();
        final PublicationOperation sale = new PublicationOperation();
        final Input input = new Input();
        final Map<Long, PublicationOperation> operations = new HashMap<>();
        final PublicationService service;
        final PublicationReadGate gate;
        final PublicationCatalogContinuity continuity;
        final Begin begin = new Begin("start-remap", 3L, 2L, 75L, 82L, Map.of("7501", "8201"),
                "同版教材 ISBN 978-0-000-00000-2 第20页目录");
        final Snapshot snapshot;
        final String originalSnapshot;
        boolean moved;
        String contentHash = "same-teaching-content";
        String sourceAsset = "same-file";
        String pointMeaning = "original-definition";
        String media = "same-stored-object";
        String targetChapter = "分与合";
        String dependencyDigest;

        Fixture() {
            var tx = mock(PlatformTransactionManager.class);
            when(tx.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
            var flags = new PublicationProperties(); flags.setEnabled(true);
            var support = new PublicationSupport(tx, new KbReviewGate(), flags);
            var graph = mock(PublicationGraph.class);
            service = new PublicationService(mapper, support, graph, mock(KbAgentSubmissionMapper.class));
            gate = new PublicationReadGate(service, checks, reviews, mock(KbPublicationReviewBridge.class));
            continuity = new PublicationCatalogContinuity(service, gate, reviews, outlines, chapters);
            row.id = 1L; row.rowVersion = 3L; row.contentVersion = 2L;
            row.lastSaleOperationId = 2L; row.status = "ON_SALE"; row.createBy = "owner";
            sale.id = 2L; sale.action = "SALE"; sale.status = "SUCCEEDED";
            sale.publicationId = row.id; sale.contentVersion = row.contentVersion;
            when(mapper.lock(row.id)).thenReturn(row);
            when(mapper.getOperation(eq(row.id), anyLong())).thenAnswer(i -> operations.get(i.<Long>getArgument(1)));
            when(mapper.operation(eq(row.id), anyString())).thenAnswer(i -> {
                String key = i.getArgument(1);
                return operations.values().stream().filter(o -> key.equals(o.operationKey)).findFirst().orElse(null);
            });
            when(mapper.catalogContinuity(row.id,sale.id)).thenAnswer(i -> operations.values().stream()
                    .filter(o -> "CATALOG_CONTINUITY".equals(o.action)).findFirst().orElse(null));
            when(mapper.insertPublicationOperation(any())).thenAnswer(i -> {
                PublicationOperation op = i.getArgument(0);
                op.id = 2L + operations.size();
                operations.put(op.id, op);
                return 1;
            });
            operations.put(sale.id, sale);
            var old = outline(75L, "2024版 ISBN 978-0-000-00000-2", "CONFIRMED");
            var target = outline(82L, null, "DRAFT");
            when(outlines.selectById(75L)).thenReturn(old);
            when(chapters.selectList(any(KbOutlineNode.class))).thenAnswer(i -> {
                KbOutlineNode query = i.getArgument(0);
                return query.getOutlineId() == 75L ? List.of(chapter(7501L, 75L, "分与合（第20页）"))
                        : List.of(chapter(8201L, 82L, targetChapter), chapter(8202L, 82L, "1～5的加、减法"));
            });
            when(outlines.selectById(82L)).thenAnswer(i -> {
                if (moved) {
                    target.setStatus("CONFIRMED");
                    target.setEdition("2024年人教版 ISBN 9780000000002");
                }
                return target;
            });
            ProductInput product = new ProductInput();
            QuestionInput ref = new QuestionInput(); ref.questionId = 41L; product.questions = List.of(ref);
            input.products = List.of(product);
            var original = evidence();
            String hash = KbReviewLedger.hash(JSON.toJSONBytes(List.of(original.contentHash(),original.facts())));
            var item = new QuestionCheck(); item.questionId = 41L; item.contentHash = hash;
            var check = new CheckResult(); check.status = "PASSED"; check.dependencyHash = "original-dependency";
            check.items = List.of(item);
            snapshot = new Snapshot(input, check);
            originalSnapshot = support.encode(snapshot); sale.snapshotJson = originalSnapshot;
            var result = new OperationResult();
            result.questionResults = List.of(new QuestionResult("41", "APPROVED", "2", "3", hash, "old", "PRD012-QUALITY-1"));
            sale.resultJson = support.encode(result);
            when(graph.read(row)).thenReturn(input);
            when(checks.materialIssues(input)).thenReturn(List.of());
            when(checks.dependency(eq(row.id), eq(input), anyList())).thenAnswer(i ->
                    dependencyDigest == null ? moved ? "migrated-dependency" : "original-dependency" : dependencyDigest);
            when(reviews.unavailableIds(List.of(41L))).thenReturn(List.of());
            when(reviews.freezeApprovals(List.of(41L))).thenAnswer(i -> Map.of(41L, evidence()));
            when(mapper.dependencyFacts(any())).thenAnswer(i -> List.of("KP:7001:" + (moved ? 1 : 0),
                    "NODE:" + node() + ":0", "OUTLINE:" + outline(), "PRODUCT:8010:0", "SOURCE_FILE:9001:3:" + sourceAsset));
            when(mapper.catalogKpSemantics(any())).thenAnswer(i -> List.of(pointMeaning));
            when(mapper.catalogMediaFacts(any())).thenAnswer(i -> List.of(media));
            when(mapper.relationLinks(any())).thenAnswer(i ->
                    List.of(new RelationLink("KP_OUTLINE", "KP", "7001", "OUTLINE", outline().split(":")[0])));
            when(mapper.relationNodes(any())).thenAnswer(i -> {
                var node = new OutlineLocation(); node.nodeId = Long.valueOf(node()); node.kpId = 7001L;
                node.outlineId = moved ? 82L : 75L; return List.of(node);
            });
        }

        boolean isCurrent() { return gate.isCurrent(row, sale, snapshot, input); }

        private ApprovalEvidence evidence() {
            List<Fact> facts = List.of(new Fact("CONTENT", "41", "same"),
                    new Fact("KP", "7001", moved ? "1" : "0"),
                    new Fact("NODE", "7001:" + node(), "chapter"),
                    new Fact("OUTLINE", outline().split(":")[0], "approval"));
            return new ApprovalEvidence(moved ? "new" : "old", "41", moved ? "5" : "3", contentHash,
                    moved ? "PRD010-QUALITY-1" : "PRD012-QUALITY-1", "reviewer", "proof", null, facts, List.of());
        }

        private String node() { return moved ? "8201" : "7501"; }

        private String outline() { return moved ? "82:1" : "75:1"; }

        private static KbOutlineNode chapter(long id, long outlineId, String title) {
            var node = new KbOutlineNode(); node.setId(id); node.setOutlineId(outlineId);
            node.setTitle(title); node.setSortOrder(1);
            return node;
        }

        private static KbOutline outline(long id, String edition, String status) {
            var out = new KbOutline(); out.setId(id); out.setEdition(edition); out.setStatus(status);
            out.setCatalogKind("TEXTBOOK"); out.setSubject("MATH"); out.setTextbookVersion("RENJIAO");
            out.setGrade("G1"); out.setTerm("FIRST"); out.setCatalogSource("ISBN 978-0-000-00000-2");
            return out;
        }
    }
}
