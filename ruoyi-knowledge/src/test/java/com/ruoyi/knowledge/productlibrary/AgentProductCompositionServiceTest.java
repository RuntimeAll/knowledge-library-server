package com.ruoyi.knowledge.productlibrary;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.alibaba.fastjson2.JSON;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.domain.KbAgentSubmission;
import com.ruoyi.knowledge.domain.KbProduct;
import com.ruoyi.knowledge.dto.KbAgentProductCompositionRequest;
import com.ruoyi.knowledge.dto.KbAgentProductCompositionRequest.FileInput;
import com.ruoyi.knowledge.mapper.KbAgentSubmissionMapper;
import com.ruoyi.knowledge.productlibrary.ProductLibraryModels.Register;
import com.ruoyi.knowledge.productlibrary.ProductLibraryModels.VersionView;
import com.ruoyi.knowledge.productlibrary.ProductLibraryModels.WorkDetail;
import com.ruoyi.knowledge.productlibrary.mapper.ProductLibraryMapper;
import com.ruoyi.knowledge.service.IKbProductService;
import com.ruoyi.knowledge.storage.IKbAssetService;
import com.ruoyi.knowledge.storage.domain.KbAsset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class AgentProductCompositionServiceTest {
    private static final String OWNER = "admin-test";
    private static final String KEY = "archive:test-round";
    private static final String HASH = "f".repeat(64);
    private final KbAgentSubmissionMapper submissions = mock(KbAgentSubmissionMapper.class);
    private final IKbProductService products = mock(IKbProductService.class);
    private final IKbAssetService assets = mock(IKbAssetService.class);
    private final ProductLibraryMapper library = mock(ProductLibraryMapper.class);
    private final ProductLibraryWriteService writes = mock(ProductLibraryWriteService.class);
    private final AgentProductCompositionService service = new AgentProductCompositionService(submissions, products, assets, library, writes);

    @Test
    void registersAllMembersTogetherBeforeCompletingOwnerKey() {
        var request = request(null, null);
        keyReceipt(request, null);
        when(assets.requireOriginal(10L)).thenReturn(asset(OWNER, "PRODUCT_ORIGINAL"));
        when(assets.requireOriginal(11L)).thenReturn(asset(OWNER, "PRODUCT_ORIGINAL"));
        when(products.createForComposition(any())).thenReturn(file(100L), file(101L));
        when(writes.registerForComposition(any(), org.mockito.ArgumentMatchers.eq(OWNER))).thenReturn(new WorkDetail("work", "title", "MATH", "SPECIAL_PRACTICE", "1",
                new VersionView("first", "work", 1, "READY", List.of(), 10L, "note"), List.of()));
        when(submissions.complete(OWNER, "COMPOSITION", KEY, 100L)).thenReturn(1);
        exact("first", 100L, "ANSWER_INLINE");

        var actual = service.archive(request, OWNER);

        var order = inOrder(products, writes, submissions);
        order.verify(products, org.mockito.Mockito.times(2)).createForComposition(any());
        var register = ArgumentCaptor.forClass(Register.class);
        order.verify(writes).registerForComposition(register.capture(), org.mockito.ArgumentMatchers.eq(OWNER));
        order.verify(submissions).complete(OWNER, "COMPOSITION", KEY, 100L);
        assertEquals("first", actual.id());
        assertEquals(List.of("MAIN", "ANSWER_INLINE"), register.getValue().files().stream().map(f -> f.role()).toList());
        assertEquals(actual.files().get(0).id(), actual.files().get(1).answerForId());
    }

    @Test
    void exactOwnerKeyReplayUsesOldVersionWithoutReadingOrChangingCurrentWork() {
        var request = request(null, null);
        keyReceipt(request, 100L);
        when(submissions.findResource(OWNER, "COMPOSITION", KEY)).thenReturn(100L);
        when(submissions.findResource("other-user", "COMPOSITION", KEY)).thenReturn(null);
        exact("old-version", 100L, "ANSWER_INLINE");

        assertEquals("old-version", service.archive(request, OWNER).id());
        assertEquals("old-version", service.find(KEY, OWNER).id());
        assertNull(service.find(KEY, "other-user"));
        verifyNoInteractions(products, writes, assets);
    }

    @Test
    void rejectsOtherOwnerOrPrivateAssetBeforeAnyMemberIsWritten() {
        var request = request(null, null);
        keyReceipt(request, null);
        when(assets.requireOriginal(10L)).thenReturn(asset("other-user", "PRODUCT_ORIGINAL"));
        assertEquals(403, assertThrows(ServiceException.class, () -> service.archive(request, OWNER)).getCode());
        when(assets.requireOriginal(10L)).thenReturn(asset(OWNER, "TASK_PRIVATE_RESULT"));
        assertEquals(403, assertThrows(ServiceException.class, () -> service.archive(request, OWNER)).getCode());
        verifyNoInteractions(products, writes);
    }

    @Test
    void rejectsAStaleContinuationBeforeStagingAnyProducts() {
        var request = request("work", "older");
        keyReceipt(request, null);
        var priorMain = new ProductLibraryRows.File();
        priorMain.rootProductId = 100L;
        priorMain.createBy = OWNER;
        var priorAnswer = new ProductLibraryRows.File();
        priorAnswer.rootProductId = 101L;
        priorAnswer.createBy = OWNER;
        when(library.files(List.of(100L, 101L))).thenReturn(List.of(priorMain, priorAnswer));
        when(library.lockRoots(List.of(100L, 101L))).thenReturn(List.of(100L, 101L));
        var active = new ProductLibraryRows.Work();
        active.state = "ACTIVE";
        active.createBy = OWNER;
        active.currentVersionId = "newer";
        when(library.lockWork("work")).thenReturn(active);

        assertEquals(409, assertThrows(ServiceException.class, () -> service.archive(request, OWNER)).getCode());
        verifyNoInteractions(products, writes, assets);
    }

    @Test
    void reusedKeyWithChangedRequestFailsBeforeWriting() {
        var saved = new KbAgentSubmission();
        saved.setRequestHash("different");
        when(submissions.lock(OWNER, "COMPOSITION", KEY)).thenReturn(saved);

        assertEquals(409, assertThrows(ServiceException.class, () -> service.archive(request(null, null), OWNER)).getCode());
        verifyNoInteractions(products, writes, assets);
    }

    private static KbAgentProductCompositionRequest request(String work, String version) {
        return new KbAgentProductCompositionRequest(KEY, "MATH", "SPECIAL_PRACTICE", work, version, "核对了两份配套",
                List.of(new FileInput("10", "练习", "MAIN", "STUDENT", 5, work == null ? null : "100", HASH, 34L),
                        new FileInput("11", "答案", "ANSWER_INLINE", "INLINE_ANSWER", 5, work == null ? null : "101", HASH, 34L)), null);
    }

    private void keyReceipt(KbAgentProductCompositionRequest request, Long main) {
        var saved = new KbAgentSubmission();
        saved.setRequestHash(ProductLibrarySupport.hash(JSON.toJSONString(request)));
        saved.setResourceId(main);
        when(submissions.lock(OWNER, "COMPOSITION", KEY)).thenReturn(saved);
    }

    private void exact(String versionId, long mainId, String answerRole) {
        var row = new ProductLibraryRows.Version();
        row.id = versionId;
        row.workId = "work";
        row.versionNo = 1;
        row.state = "READY";
        when(library.agentArchivedVersion(eq(mainId), anyString(), eq(OWNER))).thenReturn(row);
        var first = new ProductLibraryRows.Member();
        first.id = "main-member";
        first.role = "MAIN";
        first.productId = mainId;
        var second = new ProductLibraryRows.Member();
        second.id = "answer-member";
        second.role = answerRole;
        second.answerForId = first.id;
        second.productId = mainId + 1;
        when(library.members(List.of(versionId))).thenReturn(List.of(first, second));
    }

    private static KbAsset asset(String owner, String purpose) {
        var asset = new KbAsset();
        asset.setCreateBy(owner);
        asset.setPurpose(purpose);
        asset.setContentType("application/pdf");
        asset.setSha256(HASH);
        asset.setFileSize(34L);
        return asset;
    }

    private static KbProduct file(long id) {
        var product = new KbProduct();
        product.setId(id);
        return product;
    }
}
