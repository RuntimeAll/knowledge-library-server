package com.ruoyi.knowledge.composition;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.domain.KbMaterial;
import com.ruoyi.knowledge.mapper.KbAgentSubmissionMapper;
import com.ruoyi.knowledge.mapper.KbCompositionMapper;
import com.ruoyi.knowledge.mapper.KbMaterialMapper;
import com.ruoyi.knowledge.mapper.KbQuestionMapper;
import com.ruoyi.knowledge.review.KbReviewService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class CompositionDraftDeleteTest {
    private final KbCompositionMapper versions = mock(KbCompositionMapper.class);
    private final KbMaterialMapper materials = mock(KbMaterialMapper.class);
    private final KbAgentSubmissionMapper receipts = mock(KbAgentSubmissionMapper.class);
    private final KbCompositionService service = new KbCompositionService(versions, materials,
            mock(KbQuestionMapper.class), receipts, mock(KbReviewService.class));

    @BeforeEach
    void recordExists() {
        when(materials.lockById(4L)).thenReturn(new KbMaterial());
        when(versions.currentVersion(4L)).thenReturn(2);
    }

    @Test
    void multipleDraftVersionsAreRemovedBeforeTheParentWithoutRemovingIdempotency() {
        when(versions.deleteDraftVersions(4L)).thenReturn(2);
        when(materials.deleteById(4L)).thenReturn(1);
        service.deleteDraft(4L, 2);
        var ordered = inOrder(materials, versions);
        ordered.verify(materials).lockById(4L);
        ordered.verify(versions).currentVersion(4L);
        ordered.verify(materials).deleteItems(4L);
        ordered.verify(materials).deleteReferences(4L);
        ordered.verify(versions).deleteDraftVersions(4L);
        ordered.verify(materials).deleteById(4L);
        verifyNoInteractions(receipts);
    }

    @Test
    void refusesStaleAndLegacyStructures() {
        assertConflict(1);
        when(versions.currentVersion(4L)).thenReturn(null);
        assertConflict(2);
        verify(versions, never()).deleteDraftVersions(4L);
    }

    @Test
    void refusesAnyProtectedVersion() {
        when(versions.hasProtectedVersion(4L)).thenReturn(true);
        assertConflict(2);
        verify(versions, never()).deleteDraftVersions(4L);
    }

    @Test
    void refusesReferencedDrafts() {
        when(materials.countProducts(4L)).thenReturn(1L);
        assertConflict(2);
        when(materials.countProducts(4L)).thenReturn(0L);
        when(versions.hasRenderJob(4L)).thenReturn(true);
        assertConflict(2);
        verify(versions, never()).deleteDraftVersions(4L);
    }

    private void assertConflict(int expected) {
        assertEquals(409, assertThrows(ServiceException.class, () -> service.deleteDraft(4L, expected)).getCode());
    }
}
