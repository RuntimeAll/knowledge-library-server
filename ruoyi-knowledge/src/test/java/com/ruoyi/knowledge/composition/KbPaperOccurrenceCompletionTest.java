package com.ruoyi.knowledge.composition;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.mapper.*;
import com.ruoyi.knowledge.service.*;
import com.ruoyi.knowledge.storage.IKbAssetService;
import com.ruoyi.knowledge.review.KbReviewGate;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class KbPaperOccurrenceCompletionTest {
    @Test void absentScoreIsNotZeroAndPrecisionDoesNotInvalidateSameValue() {
        assertTrue(KbPaperOccurrenceCompletion.equalScore(null,null));
        assertFalse(KbPaperOccurrenceCompletion.equalScore(BigDecimal.ZERO,null));
        assertFalse(KbPaperOccurrenceCompletion.equalScore(null,BigDecimal.ZERO));
        assertTrue(KbPaperOccurrenceCompletion.equalScore(new BigDecimal("3.00"),BigDecimal.valueOf(3)));
        assertFalse(KbPaperOccurrenceCompletion.equalScore(new BigDecimal("6"), BigDecimal.valueOf(8)));
    }
    @Test void fillCannotReclassifyOrBlankAnExistingSource() {
        assertEquals("SIMULATED",KbPaperOccurrenceCompletion.fill("SIMULATED",null));
        assertEquals("FINAL",KbPaperOccurrenceCompletion.fill(null,"FINAL"));
        assertEquals("SCHOOL",KbPaperOccurrenceCompletion.fill("UNKNOWN","SCHOOL"));
        assertThrows(ServiceException.class,()->KbPaperOccurrenceCompletion.fill("COMPILED","ACTUAL_ADMINISTERED"));
    }
    @Test void staleExamVersionCannotMutateCatalog() {
        var materials=mock(KbMaterialMapper.class);
        var sources=mock(IKbSourceService.class);
        var catalog=mock(IKbCatalogService.class);
        var svc=new KbPaperOccurrenceCompletion(mock(KbCompositionMapper.class),materials,
                mock(KbSourceMapper.class),sources,mock(KbOccurrenceMapper.class),catalog,
                mock(IKbAssetService.class),mock(KbReviewGate.class));
        var cmd=new KbPaperOccurrenceCompletion.Supplement(4L,2L,5L,"1".repeat(64),"FINAL","SIMULATED",
                "SCHOOL",null,List.of(),"same paper","7".repeat(64));
        assertThrows(ServiceException.class,()->svc.supplement(3,9,cmd,"tester"));
        verifyNoInteractions(sources,catalog);
    }
}
