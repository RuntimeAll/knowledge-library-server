package com.ruoyi.knowledge.importing;

import com.ruoyi.knowledge.catalog.KbExamDetail;
import com.ruoyi.knowledge.catalog.KbExamSourcePreflight;
import com.ruoyi.knowledge.domain.KbSource;
import com.ruoyi.knowledge.importing.domain.KbImportBatch;
import com.ruoyi.knowledge.service.IKbSourceService;
import com.ruoyi.knowledge.storage.IKbAssetService;
import com.ruoyi.knowledge.storage.domain.KbAsset;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class QuestionIntakeSourcePreflightTest {
    @Test
    void sourceKindsDistinguishPracticeCandidateAndRejectedSource() {
        KbSource source = new KbSource();
        source.setId(7L);
        source.setSourceKind("OTHER");
        var ordinary = KbExamSourcePreflight.inspect(source, false);
        assertEquals("NON_EXAM_SOURCE", ordinary.status());
        assertEquals(List.of(), ordinary.missingFields());
        source.setSourceKind("EXAM");
        var candidate = KbExamSourcePreflight.inspect(source, false);
        assertEquals("EXAM_CANDIDATE", candidate.status());
        assertTrue(candidate.missingFields().containsAll(List.of("examDetail.examYear", "regions.EXAM_SCOPE",
                "examDetail.evidenceAssetId", "examDetail.paperNature")));
        source.setAuthenticityStatus("REJECTED");
        assertEquals("REJECTED_EXAM_SOURCE", KbExamSourcePreflight.inspect(source, false).status());
        var exam = new KbExamDetail();
        exam.setPaperNature("SIMULATED");
        source.setExamDetail(exam);
        assertEquals("NON_ADMINISTERED_PAPER", KbExamSourcePreflight.inspect(source, false).status());
    }

    @Test
    void historicalReceiptKeepsSubmittedIntakeAndSeparatelyReadsCurrentSource() {
        var sources = mock(IKbSourceService.class);
        var imports = mock(IKbImportService.class);
        var assets = mock(IKbAssetService.class);
        var service = new QuestionIntakeService(null, null, null, imports, assets, null, null, null, null, sources);
        String json = """
                {"schemaVersion":"question-intake/v2","intake":[{"clientKey":"example","examOccurrence":{"questionNo":"6"}}]}
                """;
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        KbImportBatch batch = new KbImportBatch();
        batch.setBatchId(11L);
        batch.setIdempotencyKey("source-check");
        batch.setSourceId(7L);
        when(imports.get(11L)).thenReturn(batch);
        KbAsset asset = new KbAsset();
        asset.setAssetId(9L);
        asset.setPurpose(QuestionIntakeService.ASSET_PURPOSE);
        asset.setSha256(QuestionIntakeService.fingerprint(bytes));
        asset.setFileSize((long) bytes.length);
        when(assets.findOwnUpload(anyString())).thenReturn(asset);
        when(assets.openContent(9L)).thenReturn(new ByteArrayInputStream(bytes));
        var check = new KbExamSourcePreflight("7", "EXAM", "EXAM_CANDIDATE", "UNVERIFIED", List.of("regions.EXAM_SCOPE"));
        when(sources.examPreflight(7L)).thenReturn(check);
        var result = service.get(11L);
        assertSame(batch, result.batch());
        assertEquals(QuestionV2Validator.JSON.readTree(bytes).get("intake").valueStream().toList(), result.intake());
        assertEquals(check, result.sourcePreflight());
    }
}
