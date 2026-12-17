package com.ruoyi.knowledge.composition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.domain.KbMaterial;
import com.ruoyi.knowledge.domain.KbMaterialReference;
import com.ruoyi.knowledge.domain.KbSource;
import com.ruoyi.knowledge.domain.KbSourceAttachment;
import com.ruoyi.knowledge.mapper.KbCompositionMapper;
import com.ruoyi.knowledge.mapper.KbMaterialMapper;
import com.ruoyi.knowledge.mapper.KbSourceMapper;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class KbCompositionSourceServiceTest {
    private final KbCompositionMapper structures = mock(KbCompositionMapper.class);
    private final KbMaterialMapper materials = mock(KbMaterialMapper.class);
    private final KbSourceMapper sources = mock(KbSourceMapper.class);
    private final KbCompositionSourceService service = new KbCompositionSourceService(structures, materials, sources);
    private final KbCompositionSourceService.Command command = new KbCompositionSourceService.Command(3, 42L);

    @BeforeEach
    void currentExam() {
        when(materials.lockById(17L)).thenReturn(new KbMaterial());
        when(structures.currentVersion(17L)).thenReturn(3);
        when(structures.version(17, 3)).thenReturn("""
                {"title":"杭州七上期末","type":"EXAM"}
                """);
    }

    @Test
    void bindsRegisteredOriginalAndLeavesSourceRecordUntouched() {
        when(sources.selectById(42L)).thenReturn(source("杭州七上期末"));
        when(sources.selectExam(42L)).thenReturn(new KbSource());
        var original = new KbSourceAttachment();
        original.setRole("ORIGINAL");
        when(sources.selectAttachments(42L)).thenReturn(List.of(original));
        when(materials.insertReference(eq(17L), any())).thenReturn(1);

        assertEquals(new KbCompositionSourceService.Result(17, 3, 42), service.bind(17, command));
        var capture = ArgumentCaptor.forClass(KbMaterialReference.class);
        verify(materials).insertReference(eq(17L), capture.capture());
        assertEquals(42L, capture.getValue().getSourceId());
        verify(sources, never()).update(any());
    }

    @Test
    void refusesChangingAnExistingSourceButAllowsExactReplay() {
        var existing = new KbMaterialReference();
        existing.setSourceId(42L);
        when(materials.selectReferences(17L)).thenReturn(List.of(existing));
        assertEquals(42L, service.bind(17, command).sourceId());
        assertEquals(409, assertThrows(ServiceException.class,
                () -> service.bind(17, new KbCompositionSourceService.Command(3, 77L))).getCode());
        verifyNoInteractions(sources);
        verify(materials, never()).insertReference(any(), any());
    }

    @Test
    void rejectsStaleVersionAndDifferentPaper() {
        assertEquals(409, assertThrows(ServiceException.class,
                () -> service.bind(17, new KbCompositionSourceService.Command(2, 42L))).getCode());
        when(sources.selectById(42L)).thenReturn(source("另一份数学卷"));
        assertEquals(400, assertThrows(ServiceException.class, () -> service.bind(17, command)).getCode());
        verify(materials, never()).insertReference(any(), any());
    }

    private KbSource source(String title) {
        var source = new KbSource();
        source.setTitle(title);
        source.setSourceKind("EXAM");
        return source;
    }
}
