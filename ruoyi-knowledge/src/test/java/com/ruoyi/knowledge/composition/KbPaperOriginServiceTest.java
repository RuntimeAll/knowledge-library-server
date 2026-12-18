package com.ruoyi.knowledge.composition;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.domain.*;
import com.ruoyi.knowledge.mapper.*;
import com.ruoyi.knowledge.service.IKbSourceService;
import com.ruoyi.knowledge.service.IKbCatalogService;
import com.ruoyi.knowledge.storage.IKbAssetService;
import com.ruoyi.knowledge.catalog.KbExamDetail;
import com.ruoyi.knowledge.catalog.KbRegion;
import com.ruoyi.knowledge.catalog.KbRegionLink;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class KbPaperOriginServiceTest {
    private final KbCompositionMapper papers = mock(KbCompositionMapper.class);
    private final KbMaterialMapper materials = mock(KbMaterialMapper.class);
    private final IKbSourceService sources = mock(IKbSourceService.class);
    private final KbOccurrenceMapper occurrences = mock(KbOccurrenceMapper.class);
    private final KbQuestionMapper questions = mock(KbQuestionMapper.class);
    private final IKbCatalogService catalog = mock(IKbCatalogService.class);
    private final IKbAssetService assets = mock(IKbAssetService.class);
    private final KbSource source = new KbSource();
    private final KbQuestion q = new KbQuestion();
    private final KbPaperOriginService service = new KbPaperOriginService(papers, materials, sources,
            occurrences, questions, catalog, assets);

    @Test void rejectsStaleVersionBeforeLoadingTheSource() {
        when(papers.currentVersion(5)).thenReturn(2);
        assertThrows(ServiceException.class, () -> service.read(5, 1));
        verifyNoInteractions(sources);
    }

    private void setup() {
        when(papers.currentVersion(5)).thenReturn(2);
        String paper = """
                {"title":"九上期末","type":"EXAM","scoringMode":"NONE",
                 "nodes":[{"nodeId":"root","level":"ROOT","title":"九上","sortOrder":1}],
                 "slots":[{"slotId":"first","nodeId":"root","seq":1,"questionId":"4"}]}
                """;
        when(papers.version(5, 2)).thenReturn(paper);
        when(papers.version(5, 1)).thenReturn(paper.replaceFirst("\\{",
                "{\"sourceSnapshot\":{\"snapshotSha256\":\"" + "a".repeat(64) + "\"},"));
        var reference = new KbMaterialReference();
        reference.setSourceId(13L);
        when(materials.selectReferences(5L)).thenReturn(List.of(reference));
        var original = new KbSourceAttachment();
        original.setAssetId(11L);
        original.setRole("ORIGINAL");
        source.setId(13L);
        original.setSourceId(13L);
        source.setSourceKind("EXAM");
        source.setTitle("九上期末");
        source.setSubject("MATH");
        source.setRowVersion(1L);
        source.setAttachments(List.of(original));
        source.setRegions(List.of());
        when(sources.get(13L)).thenReturn(source);
        q.setStemHash("f".repeat(64));
        q.setContentKind("EXERCISE");
        q.setId(4L);
        q.setRowVersion(3L);
        q.setSubject("MATH");
        q.setStatus("READY");
        when(questions.selectTeacherPageBodies(List.of(4L))).thenReturn(List.of(q));
    }

    private KbOccurrence verifiedRef(long id, long sourceId) {
        var ref = new KbOccurrence();
        ref.setSourceId(sourceId);
        ref.setQuestionId(4L);
        ref.setId(id);
        ref.setMatchStatus("VERIFIED");
        ref.setQuestionNo("1");
        ref.setMatchedStemHash(q.getStemHash());
        return ref;
    }

    @Test void sharedQuestionUsesItsBoundPaperWithoutChangingPriorApproval() {
        setup();
        var other = verifiedRef(23, 56);

        when(occurrences.forQuestions(List.of(4L))).thenReturn(List.of(other));
        var result = service.read(5, 2);
        assertEquals("VERSION_SLOT", result.positions().get(0).mode());
        assertNull(result.positions().get(0).occurrenceId());
        assertFalse(result.positions().get(0).verifiedExam());
        assertEquals(1, result.importArchive().structureVersion());
        assertEquals("FINAL", result.examType());
        assertEquals("TITLE", result.examTypeBasis());
        verify(occurrences, never()).insert(any());
        verify(questions, never()).update(any());
    }

    @Test void verificationRequiresCurrentOriginalAndStemFromSameSource() {
        setup();
        var exam = new KbExamDetail();
        exam.setEvidenceAssetId(11L);
        source.setExamDetail(exam);
        var same = verifiedRef(10, 13);
        when(occurrences.forQuestions(List.of(4L))).thenReturn(List.of(verifiedRef(23, 56), same));
        assertFalse(service.read(5, 2).positions().get(0).verifiedExam());
        when(catalog.realExam(source)).thenReturn(true);
        var position = service.read(5, 2).positions().get(0);
        assertEquals("10", position.occurrenceId());
        assertTrue(position.verifiedExam());
        same.setMatchedStemHash("a".repeat(64));
        position = service.read(5, 2).positions().get(0);
        assertFalse(position.verifiedExam());
        assertEquals("STALE", position.occurrenceStatus());
        same.setMatchedStemHash(q.getStemHash());
        exam.setEvidenceAssetId(17L);
        assertFalse(service.read(5, 2).positions().get(0).verifiedExam());
    }

    @Test void rejectsUnresolvedOriginsAndInvalidOriginal() {
        setup();
        var first = new KbMaterialReference();
        first.setSourceId(13L);
        var second = new KbMaterialReference();
        second.setSourceId(56L);
        when(materials.selectReferences(5L)).thenReturn(List.of(first, second));
        assertThrows(ServiceException.class, () -> service.read(5, 2));
        when(materials.selectReferences(5L)).thenReturn(List.of(first));
        when(occurrences.forQuestions(List.of(4L))).thenReturn(List.of(verifiedRef(1, 13), verifiedRef(2, 13)));
        assertThrows(ServiceException.class, () -> service.read(5, 2));
        var rejected = verifiedRef(1, 13);
        rejected.setMatchStatus("REJECTED");
        when(occurrences.forQuestions(List.of(4L))).thenReturn(List.of(rejected));
        assertThrows(ServiceException.class, () -> service.read(5, 2));
        when(occurrences.forQuestions(List.of(4L))).thenReturn(List.of());
        when(assets.requireOriginal(11L)).thenThrow(new ServiceException("资产未就绪", 409));
        assertThrows(ServiceException.class, () -> service.read(5, 2));
    }

    @Test void conflictingExamFieldsDoNotSilentlyOverrideTheCatalogue() {
        setup();
        var exam = new KbExamDetail();
        exam.setGrade("G8");
        exam.setExamYear(2025);
        source.setExamDetail(exam);
        var result = service.read(5, 2);
        assertEquals("G8", result.grade());
        assertEquals(2025, result.examYear());
        source.setGrade("G9");
        assertThrows(ServiceException.class, () -> service.read(5, 2));
    }

    @Test void titleOriginMustIncludeTheApplicableCityAndItsChild() {
        setup();
        var applicable = new KbRegionLink();
        applicable.setRole("APPLICABLE");
        applicable.setRegionCode("33010000");
        applicable.setName("杭州市");
        source.setRegions(List.of(applicable));
        var district = new KbRegion();
        district.setStatus("0");
        district.setRegionCode("33010500");
        district.setParentCode("33010000");
        district.setName("拱墅区");
        when(catalog.regions("33010000", null)).thenReturn(List.of(district));
        source.setTitle("2025年杭州市拱墅区七年级期末试卷");
        assertEquals("TITLE", service.read(5, 2).regions().get(1).basis());
        source.setTitle("2025年拱墅区七年级期末试卷");
        assertEquals(1, service.read(5, 2).regions().size());
    }
}
