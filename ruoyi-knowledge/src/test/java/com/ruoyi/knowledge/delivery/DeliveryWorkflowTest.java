package com.ruoyi.knowledge.delivery;

import com.alibaba.fastjson2.JSON;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.delivery.DeliveryView.Access;
import com.ruoyi.knowledge.delivery.DeliveryView.Template;
import com.ruoyi.knowledge.domain.KbAgentSubmission;
import com.ruoyi.knowledge.domain.KbProduct;
import com.ruoyi.knowledge.dto.KbAgentProductRequest;
import com.ruoyi.knowledge.importing.KbCurrentPartProjection.Body;
import com.ruoyi.knowledge.mapper.KbAgentSubmissionMapper;
import com.ruoyi.knowledge.mapper.KbProductMapper;
import com.ruoyi.knowledge.productlibrary.ProductLibraryModels.ContentFile;
import com.ruoyi.knowledge.productlibrary.ProductLibraryModels.VersionView;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;
import static com.ruoyi.knowledge.delivery.DeliveryFixture.ACCESS;
import static com.ruoyi.knowledge.delivery.DeliveryFixture.HASH;
import static com.ruoyi.knowledge.delivery.DeliveryFixture.pdf;
import static com.ruoyi.knowledge.delivery.DeliveryFixture.request;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DeliveryWorkflowTest {
    private final JsonMapper json = JsonMapper.builder().build();
    private final KbProductMapper files = mock(KbProductMapper.class);
    private final DeliveryBindings bindings = mock(DeliveryBindings.class);
    private final Map<Long, KbProduct> store = new HashMap<>();
    private final Map<String, KbAgentSubmission> claims = new HashMap<>();
    private DeliveryFixture fixture;

    @BeforeEach
    void setup() {
        var keys = mock(KbAgentSubmissionMapper.class);
        when(keys.claim(any(), any(), any(), any())).thenAnswer(call -> {
            var receipt = claims.computeIfAbsent(call.getArgument(2), k -> new KbAgentSubmission());
            if (receipt.getRequestHash() == null) { receipt.setRequestHash(call.getArgument(3)); }
            return 1;
        });
        when(keys.lock(any(), any(), any())).thenAnswer(call -> claims.get(call.getArgument(2)));
        when(keys.complete(any(), any(), any(), any())).thenAnswer(call -> {
            claims.get(call.getArgument(2)).setResourceId(call.getArgument(3));
            return 1;
        });
        when(files.selectById(any())).thenAnswer(call -> store.get(call.getArgument(0)));
        when(files.lockById(any())).thenAnswer(call -> store.get(call.getArgument(0)));
        when(files.nextVersion(any())).thenReturn(2);
        when(files.insert(any())).thenAnswer(call -> {
            KbProduct file = call.getArgument(0);
            file.setId(100L + store.size());
            if (file.getRootProductId() == null) { file.setRootProductId(file.getId()); }
            store.put(file.getId(), file);
            return 1;
        });
        fixture = new DeliveryFixture(files, keys, bindings);
    }

    @Test
    void distinctHistoriesAndReadbackAfterDeselection() {
        for (String side : List.of("SHOW", "HIDE")) {
            long base = "SHOW".equals(side) ? 1000 : 2000;
            var old = save(request(side, base, null));
            var revised = save(request(side, base + 1, old.getId()));
            assertEquals(5, fixture.read(old).items().size());
            var view = fixture.read(revised);
            assertEquals(2, view.versionNo());
            assertEquals(old.getId(), revised.getRootProductId());
            assertEquals(List.of(13, 17, 18, 19), view.items().stream().map(DeliveryView.Position::sourcePosition).toList());
            assertEquals("44@2/uuid-13", view.items().get(0).slotKey());
            assertEquals("EXTERNAL_ROSTER", view.template().binding());
            assertEquals("EXTERNAL_ROSTER", view.items().get(0).basis());
            assertEquals("COMBINED", view.audienceRole());
            assertEquals("RED_APPENDIX", view.answerLayout());
            assertEquals(side, view.sourceVisibility());
            assertEquals("ASSET", view.download().kind());
            assertEquals("PARTIAL", view.status());
            assertTrue(view.gaps().containsAll(List.of("REVISION_MISSING", "OFFICIAL_ROSTER_NOT_FROZEN")));
            assertNull(view.items().get(0).contentRevisionId());
            assertTrue(revised.getQuestionRefs().isEmpty());
            assertFalse(revised.getSnapshotJson().contains("v2Archive"));
            assertFalse(json.writeValueAsString(revised).contains("deliveryEvidence"));
        }
        verify(fixture.registrar, times(4)).registerLocal(any());
        assertEquals(4, store.size());
    }

    @Test
    void sameKeySameRequestReusesAndEachChangedProofConflicts() {
        var first = save(request("SHOW", 1000, null));
        assertEquals(first.getId(), save(request("SHOW", 1000, null)).getId());
        fail(409, () -> save(request("HIDE", 1000, null)));
        fail(409, () -> save(edit(e -> e.put("reviewRef", "changed"))));
        fail(409, () -> save(edit(e -> e.put("rosterSha256", "e".repeat(64)))));
        fail(409, () -> save(edit(e -> e.getJSONArray("items").getJSONObject(0).put("page", 2))));
        fail(409, () -> save(new KbAgentProductRequest("file-1000", request("SHOW", 1000, null).product())));
        verify(files).insert(any());
        verify(fixture.locks).lockById(11L);
    }

    @Test
    void previousVisibilityCannotBeCrossed() {
        var original = save(request("SHOW", 1000, null));
        fail(409, () -> save(request("HIDE", 1001, original.getId())));
        assertEquals(1, store.size());
    }

    @Test
    void staleQuestionsAndMisplacedSlotsFailBeforeWrite() {
        fail(409, () -> save(edit(e -> item(e).put("sourcePosition", 13))));
        claims.clear();
        fail(409, () -> save(edit(e -> item(e).getJSONObject("sourceSlot").put("slotId", "uuid-13"))));
        claims.clear();
        fail(409, () -> save(edit(e -> item(e).put("questionRowVersion", "1"))));
        claims.clear();
        fail(409, () -> save(edit(e -> item(e).put("contentRevisionId", "222"))));
        claims.clear();
        fail(409, () -> save(edit(e -> item(e).put("contentHash", "4".repeat(64)))));
        claims.clear();
        fail(409, () -> save(edit(e -> item(e).remove("contentRevisionId"))));
        verify(files, never()).insert(any());
    }

    @Test
    void incompatibleRoleOrUntrustedEvidenceFails() {
        fail(400, () -> save(edit(e -> e.put("basis", "FROZEN"))));
        claims.clear();
        fail(400, () -> save(edit(e -> item(e).put("answerPage", 2))));
        claims.clear();
        fail(400, () -> save(edit(e -> item(e).put("slotKey", "44@2/uuid-13"))));
        claims.clear();
        var bad = request("SHOW", 1000, null);
        bad.profile().setAudienceRole("INLINE_ANSWER");
        fail(400, () -> save(bad));
        claims.clear();
        fail(400, () -> save(edit(e -> e.getJSONArray("items").getJSONObject(1).put("partKey", "P2"))));
        claims.clear();
        fail(409, () -> save(edit(e -> e.put("fileSha256", HASH))));
        claims.clear();
        fixture.published.setDefinitionHash("e".repeat(64));
        fail(409, () -> save(request("SHOW", 1000, null)));
        verify(files, never()).insert(any());
    }

    @Test
    void oneSelectedPartPreservesPrerequisiteWithoutIncreasingPositionCount() {
        when(fixture.projection.read(any(), anyString())).thenReturn(new Body("", "", List.of("P1", "P2"), List.of(), null));
        var file = save(edit(e -> {
            item(e).put("partKey", "P2");
            item(e).put("requiresPartKeys", List.of("P1"));
        }));
        assertEquals(5, fixture.read(file).items().size());
        assertEquals(List.of("P1"), fixture.read(file).items().get(0).requiresPartKeys());
        claims.clear();
        fail(409, () -> save(edit(e -> {
            item(e).put("partKey", "P1");
            item(e).put("requiresPartKeys", List.of("P2"));
        })));
    }

    @Test
    void explicitWorkMismatchNeverFallsBackToAsset() {
        var file = save(request("SHOW", 1000, null));
        var member = new ContentFile("m", "100", "MAIN", null, "1000", "old.pdf", "application/pdf",
                200L, pdf(1000).getSha256(), 3, true);
        when(fixture.library.version("w", "v")).thenReturn(new VersionView("v", "w", 7, "READY",
                List.of(member), 0L, null));
        var query = DeliveryQuery.parse("100", Map.of("workId", List.of("w"), "versionId", List.of("v"),
                "memberId", List.of("m"), "sha256", List.of(pdf(1000).getSha256())));
        assertEquals("WORK_MEMBER", fixture.lookup.read(query, ACCESS).download().kind());
        assertEquals(1, fixture.lookup.read(query, ACCESS).versionNo());
        assertNull(fixture.read(file).workId());
        fail(409, () -> fixture.lookup.read(new DeliveryQuery(100, null, null, null, "w", "v", "other"), ACCESS));
        fail(409, () -> fixture.lookup.read(new DeliveryQuery(100, 2, "1000", null, null, null, null), ACCESS));
        fail(409, () -> fixture.lookup.read(new DeliveryQuery(100, null, null, HASH, null, null, null), ACCESS));
    }

    @Test
    void hiddenEvidenceAndDownloadGuard() {
        var file = save(request("SHOW", 1000, null));
        var query = DeliveryQuery.parse(file.getId().toString(), Map.of());
        var hidden = fixture.lookup.read(query, new Access(false, false, false, false, false));
        assertTrue(hidden.items().isEmpty());
        assertNull(hidden.sha256());
        assertNull(hidden.rosterSha256());
        assertNull(hidden.reviewRef());
        assertNull(hidden.template().templateVersionId());
        assertEquals("UNAVAILABLE", hidden.download().kind());
        verify(fixture.renders, never()).assertAssetDownload(any());
        doThrow(new ServiceException("internal job", 403)).when(fixture.renders).assertAssetDownload(1000L);
        var denied = fixture.lookup.read(query, new Access(true, true, false, true, true));
        assertNull(denied.items().get(0).sourceSlot());
        assertEquals("UNAVAILABLE", denied.download().kind());
        assertFalse(json.writeValueAsString(denied).contains("internal job"));
    }

    @Test
    void legacyManualBindingAndNullRosterStayUnknown() {
        var old = legacy("{}");
        when(bindings.forFile(100L, null)).thenReturn(List.of(new Template("40", "70", 1, HASH,
                null, null, "MANUAL")));
        var result = fixture.read(old);
        assertEquals("UNRECORDED", result.status());
        assertEquals("MANUAL", result.template().binding());
        assertEquals("UNKNOWN", result.answerLayout());
        assertEquals("UNKNOWN", result.sourceVisibility());
        assertEquals("ASSET", result.download().kind());
        assertTrue(result.items().isEmpty());
        assertEquals("{}", old.getSnapshotJson());
    }

    @Test
    void nativeSlotsAndLegacySameQuestionAppearTwiceWithoutLiveBackfill() {
        var old = legacy("""
                {"questionRefs":[{"seq":1,"questionId":"13","questionRowVersion":"0","stemHash":"abc"},
                                 {"seq":2,"questionId":"13","questionRowVersion":"0"}],
                 "v2Archive":{"compositionRef":{"compositionId":"44","structureVersion":2},
                 "slots":[{"slotId":"a","questionId":"13","rowVersion":"0"},
                          {"slotId":"b","questionId":"13","rowVersion":"0"}]}}
                """);
        var result = fixture.read(old);
        assertEquals(List.of("a", "b"), result.items().stream().map(DeliveryView.Position::slotKey).toList());
        assertEquals("FROZEN", result.items().get(0).basis());
        assertNull(result.items().get(0).contentHash());
        assertNull(result.items().get(0).page());
        verify(fixture.questions, never()).get(any());
    }

    @Test
    void strictEnvelopeAndQueryRejectMisspellingsAndPartialIdentifiers() {
        assertThrows(JacksonException.class, () -> edit(e -> e.put("unsupported", "guess")));
        assertThrows(JacksonException.class, () -> edit(e -> item(e).put("unsupported", "guess")));
        fail(400, () -> DeliveryQuery.parse("1", Map.of("memberId", List.of("m"))));
        fail(400, () -> DeliveryQuery.parse("1", Map.of("versionNo", List.of("2"))));
        fail(400, () -> DeliveryQuery.parse("1", Map.of("sha256", List.of(HASH, HASH))));
        fail(400, () -> DeliveryQuery.parse("1", Map.of("fileSha256", List.of(HASH))));
    }

    private static com.alibaba.fastjson2.JSONObject item(com.alibaba.fastjson2.JSONObject evidence) {
        return evidence.getJSONArray("items").getJSONObject(0);
    }

    private KbAgentProductRequest edit(Consumer<com.alibaba.fastjson2.JSONObject> mutate) {
        var request = request("SHOW", 1000, null);
        var object = JSON.parseObject(json.writeValueAsString(Map.of("externalKey", request.externalKey(),
                "product", Map.of("title", request.product().getTitle(), "assetId", "1000"),
                "profile", Map.of("subject", "MATH", "resourceType", "DAILY_PRACTICE", "originKind", "AUTHORED",
                        "audienceRole", "COMBINED", "catalogStatus", "DRAFT", "provenanceStatus", "UNKNOWN"),
                "questionRefs", List.of(), "deliveryEvidence", request.deliveryEvidence())));
        mutate.accept(object.getJSONObject("deliveryEvidence"));
        return json.readValue(object.toJSONString(), KbAgentProductRequest.class);
    }

    @Test
    void ordinaryStudentPdfAcceptsDraftBindingsAndExplicitGapsWithoutApproval() {
        var request = ordinary();
        var saved = save(request);
        assertEquals(saved.getId(), save(ordinary()).getId());
        var view = fixture.read(saved);
        assertEquals("PARTIAL", view.status());
        assertEquals("STUDENT", view.audienceRole());
        assertEquals("UNKNOWN", view.answerLayout());
        assertEquals("UNKNOWN", view.sourceVisibility());
        assertEquals("UNKNOWN", view.template().binding());
        assertTrue(view.gaps().containsAll(List.of("OFFICIAL_ROSTER_NOT_FROZEN", "QUESTION_UNBOUND")));
        assertEquals(3, view.items().size());
        assertEquals("BOUND", view.items().get(0).bindingStatus());
        assertEquals("11", view.items().get(0).questionId());
        assertEquals("client-a", view.items().get(0).clientKey());
        assertEquals("UNBOUND", view.items().get(1).bindingStatus());
        assertTrue(view.items().get(1).gaps().contains("QUESTION_UNBOUND"));
        assertNull(view.items().get(1).questionId());
        assertNull(view.items().get(1).answerPage());
        assertTrue(view.items().get(2).gaps().contains("REVISION_MISSING"));
        assertTrue(saved.getQuestionRefs().isEmpty());
        assertFalse(json.writeValueAsString(saved).contains("client-a"));
        verify(fixture.locks).lockDeliveryQuestions(List.of(11L, 13L));
        verify(fixture.locks).selectAssetsForQuestions(List.of(11L, 13L));
        verify(fixture.locks).selectKpsForQuestions(List.of(11L, 13L));
        verify(fixture.questions, never()).get(any());
        verify(fixture.reviews, never()).assertUsable(any());
    }

    @Test
    void attachmentPreservesPriorVersionAndReplaysAfterQuestionsChange() {
        var draft = ordinary();
        var file = unrecorded(draft);
        var request = new DeliveryEvidenceAttachment.Request(4, "1000", draft.deliveryEvidence());
        when(files.completeQuestionRoster(any())).thenReturn(1);
        var receipt = fixture.attachment.attach("100", request, "teacher");
        assertFalse(receipt.reused());
        assertEquals(2, receipt.boundCount());
        assertEquals(3, receipt.itemCount());
        assertEquals("DRAFT", file.getProfile().getCatalogStatus());
        assertEquals("UNKNOWN", file.getProfile().getProvenanceStatus());
        assertEquals(4, file.getVersionNo());
        assertEquals(98L, file.getPreviousProductId());
        assertEquals(1000L, file.getAssetId());
        assertTrue(file.getQuestionRefs().isEmpty());
        assertEquals("keep", JSON.parseObject(file.getSnapshotJson()).getString("legacyKey"));
        assertEquals("PARTIAL", fixture.read(file).status());
        when(fixture.reviews.contentHash(any())).thenReturn("d".repeat(64));
        assertTrue(fixture.attachment.attach("100", request, "teacher").reused());
        verify(fixture.locks).lockDeliveryQuestions(List.of(11L, 13L));
        fail(409, () -> fixture.attachment.attach("100", new DeliveryEvidenceAttachment.Request(
                4, "1000", ordinary(e -> e.put("rosterSha256", "c".repeat(64))).deliveryEvidence()), "teacher"));
        verify(files).completeQuestionRoster(any());
    }

    @Test
    void attachmentRejectsPublishedProductsFrozenRostersAndStaleFiles() {
        var draft = ordinary();
        var file = unrecorded(draft);
        var proof = draft.deliveryEvidence();
        var request = new DeliveryEvidenceAttachment.Request(4, "1000", proof);
        fail(409, () -> fixture.attachment.attach("100", request, "notOwner"));
        for (String type : List.of("COURSEWARE", "DAILY_PRACTICE")) {
            file.getProfile().setResourceType(type);
            fail(409, () -> fixture.attachment.attach("100", request, "teacher"));
        }
        file.getProfile().setResourceType("WORKSHEET");
        fail(409, () -> fixture.attachment.attach("100", new DeliveryEvidenceAttachment.Request(
                1, "1000", proof), "teacher"));
        fail(409, () -> fixture.attachment.attach("100", new DeliveryEvidenceAttachment.Request(
                4, "1001", proof), "teacher"));
        fail(409, () -> fixture.attachment.attach("100", new DeliveryEvidenceAttachment.Request(
                4, "1000", ordinary(e -> e.put("fileSha256", HASH)).deliveryEvidence()), "teacher"));
        when(bindings.hasPublication(100L)).thenReturn(true);
        fail(409, () -> fixture.attachment.attach("100", request, "teacher"));
        when(bindings.hasPublication(100L)).thenReturn(false);
        file.getProfile().setCatalogStatus("READY");
        fail(409, () -> fixture.attachment.attach("100", request, "teacher"));
        file.getProfile().setCatalogStatus("DRAFT");
        for (String field : List.of("questionRosterFreeze", "v2Archive", "deliveryEvidence", "questionRefs")) {
            var snapshot = JSON.parseObject(file.getSnapshotJson());
            snapshot.put(field, field.equals("questionRefs") ? List.of(Map.of("seq", 1)) : Map.of());
            String original = file.getSnapshotJson();
            file.setSnapshotJson(snapshot.toJSONString());
            fail(409, () -> fixture.attachment.attach("100", request, "teacher"));
            file.setSnapshotJson(original);
        }
        verify(files, never()).completeQuestionRoster(any());
    }

    @Test
    void allUnboundSlotsSkipQuestionQueriesAndVersionRaceRejectsWholeRequest() {
        var draft = ordinary(e -> {
            var unbound = e.getJSONArray("items").getJSONObject(1);
            unbound.put("seq", 1);
            e.put("items", List.of(unbound));
        });
        var file = unrecorded(draft);
        var request = new DeliveryEvidenceAttachment.Request(4, "1000", draft.deliveryEvidence());
        when(files.completeQuestionRoster(any())).thenReturn(0);
        fail(409, () -> fixture.attachment.attach("100", request, "teacher"));
        verify(fixture.locks, never()).lockDeliveryQuestions(any());
        verify(fixture.reviews, never()).contentHash(any());
        verify(files).completeQuestionRoster(file);
    }

    @Test
    void ordinaryBindsOnlyExactRowsAndNeverSmugglesOfficialEvidence() {
        fail(400, () -> save(ordinary(e -> item(e).put("partKey", "P1"))));
        claims.clear();
        fail(400, () -> save(ordinary(e -> item(e).put("bindingStatus", "UNBOUND"))));
        claims.clear();
        fail(400, () -> save(ordinary(e -> item(e).put("page", 5))));
        claims.clear();
        fail(409, () -> save(ordinary(e -> item(e).put("questionRowVersion", "1"))));
        claims.clear();
        fail(409, () -> save(ordinary(e -> item(e).remove("contentRevisionId"))));
        claims.clear();
        fail(409, () -> save(ordinary(e -> item(e).put("contentHash", "e".repeat(64)))));
        verify(files, never()).insert(any());
    }

    private KbProduct unrecorded(KbAgentProductRequest draft) {
        var file = legacy("""
                {"schemaVersion":"kb-product-snapshot/v2","profile":{"catalogStatus":"DRAFT"},
                 "questionRefs":[],"legacyKey":"keep"}
                """);
        file.setVersionNo(4);
        file.setRowVersion(2L);
        file.setPreviousProductId(98L);
        file.setProfile(draft.profile());
        file.setCreateBy("teacher");
        file.setQuestionRefs(List.of());
        return file;
    }

    private KbAgentProductRequest ordinary() { return ordinary(e -> {}); }

    private KbAgentProductRequest ordinary(Consumer<com.alibaba.fastjson2.JSONObject> mutate) {
        var draft = edit(e -> {
            e.put("schemaVersion", "kb-delivery-evidence/v2");
            for (var key : List.of("answerLayout", "reviewRef", "template", "sourceVisibility")) { e.remove(key); }
            e.put("items", JSON.parseArray("""
                    [{"seq":1,"slotKey":"一-1","clientKey":"client-a","bindingStatus":"BOUND",
                      "questionId":"11","questionRowVersion":"0","contentRevisionId":"111","contentHash":"%s","page":1},
                     {"seq":2,"slotKey":"一-2","clientKey":"client-b","bindingStatus":"UNBOUND","page":2},
                     {"seq":3,"slotKey":"一-3","clientKey":"client-c","bindingStatus":"BOUND",
                      "questionId":"13","questionRowVersion":"0","contentHash":"%s","page":2}]
                    """.formatted(HASH, HASH)));
            mutate.accept(e);
        });
        draft.profile().setAudienceRole("STUDENT");
        draft.profile().setResourceType("WORKSHEET");
        return draft;
    }

    private KbProduct legacy(String snapshot) {
        var file = request("SHOW", 1000, null).product();
        file.setId(100L);
        file.setVersionNo(1);
        file.setSnapshotJson(snapshot);
        store.put(100L, file);
        return file;
    }

    private KbProduct save(KbAgentProductRequest request) { return fixture.submit.saveProduct(request, "teacher"); }

    private static void fail(int code, Runnable action) {
        assertEquals(code, assertThrows(ServiceException.class, action::run).getCode());
    }
}
