package com.ruoyi.knowledge.layout;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.layout.KbExperienceProductBindingService.Change;
import com.ruoyi.knowledge.layout.KbExperienceProductBindingService.Manual;
import com.ruoyi.knowledge.layout.KbExperienceProductBindingService.Row;
import com.ruoyi.knowledge.layout.KbExperienceProductBindingService.State;
import com.ruoyi.knowledge.mapper.KbExperienceProductBindingMapper;
import com.ruoyi.knowledge.mapper.KbLayoutMapper;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class KbExperienceProductBindingServiceTest {
    private final KbLayoutMapper layouts = mock(KbLayoutMapper.class);
    private final KbExperienceProductBindingMapper bindings = mock(KbExperienceProductBindingMapper.class);
    private final KbExperienceProductBindingService service = new KbExperienceProductBindingService(layouts, bindings);
    private final long productId = 9007199254740993L;

    @Test
    void inferredLinkCanBeHiddenAndThenBoundAtDirectoryScope() {
        var template = new KbExperience();
        when(layouts.lockExperience(3L)).thenReturn(template);
        when(layouts.experience(3L)).thenReturn(template);
        when(bindings.lockProduct(productId)).thenReturn(productId);
        when(bindings.product(productId)).thenReturn(productId);
        var inferred = new Row(Long.toString(productId), "样张", "19", "55", "STUDENT",
                "ON_SALE", "RENDER", 0L, 2, 1, true);
        when(bindings.list(3L, null, "", productId, 0, 1)).thenReturn(List.of(inferred));
        var excluded = new Manual("EXCLUDED", 1L, null);
        var rebound = new Manual("BOUND", 2L, null);
        when(bindings.lockManual(3L, productId)).thenReturn(null, excluded, excluded, rebound);
        when(bindings.manual(3L, productId)).thenReturn(null, excluded);
        when(bindings.insert(3L, productId, null, "EXCLUDED", "admin")).thenReturn(1);
        when(bindings.update(3L, productId, null, "BOUND", "admin", 1L)).thenReturn(1);

        assertEquals(new State("BOUND", 0L, "19"), service.state(3L, productId));
        assertEquals(new State("EXCLUDED", 1L, null), service.change(3L, productId,
                new Change("EXCLUDED", null, 0L), "admin"));
        assertEquals(new State("EXCLUDED", 1L, null), service.state(3L, productId));
        assertEquals(new State("BOUND", 2L, null), service.change(3L, productId,
                new Change("BOUND", null, 1L), "admin"));
        var holds = inOrder(layouts, bindings);
        holds.verify(layouts).lockExperience(3L);
        holds.verify(bindings).lockProduct(productId);
        holds.verify(bindings).lockManual(3L, productId);
        holds.verify(bindings).insert(3L, productId, null, "EXCLUDED", "admin");
    }

    @Test
    void invalidScopeAndStaleWritesFailWithoutSideEffects() {
        when(layouts.lockExperience(3L)).thenReturn(new KbExperience());
        when(bindings.lockProduct(productId)).thenReturn(productId);
        var wrongVersion = new KbExperienceVersion();
        wrongVersion.setExperienceId(4L);
        when(layouts.lockVersion(22L)).thenReturn(wrongVersion);
        when(bindings.lockManual(3L, productId)).thenReturn(new Manual("BOUND", 2L, null));

        assertEquals(400, assertThrows(ServiceException.class,
                () -> service.change(3L, productId, new Change("BOUND", "22", 0L), "admin")).getCode());
        assertEquals(400, assertThrows(ServiceException.class,
                () -> service.change(3L, productId, new Change("BOUND", "1.2", 0L), "admin")).getCode());
        assertEquals(409, assertThrows(ServiceException.class,
                () -> service.change(3L, productId, new Change("BOUND", null, 0L), "admin")).getCode());
        assertEquals(new State("BOUND", 2L, null), service.change(3L, productId, new Change("BOUND", null, 2L), "admin"));
        verify(bindings, never()).insert(anyLong(), anyLong(), any(), anyString(), anyString());
        verify(bindings, never()).update(anyLong(), anyLong(), any(), anyString(), anyString(), anyLong());
    }

    @Test
    void serverPaginationPreservesTotalForAnEmptyPage() {
        when(layouts.experience(1L)).thenReturn(new KbExperience());
        when(bindings.count(1L, null, "题")).thenReturn(22L);
        assertEquals(22L, service.list(1L, null, " 题 ", 3, 12).total());
        verify(bindings, never()).list(anyLong(), any(), anyString(), any(), anyLong(), anyInt());
        assertEquals(400, assertThrows(ServiceException.class, () -> service.list(1L, null, "", 1, 101)).getCode());
    }
}
