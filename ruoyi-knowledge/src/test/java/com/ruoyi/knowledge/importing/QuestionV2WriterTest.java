package com.ruoyi.knowledge.importing;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.domain.KbQuestion;
import com.ruoyi.knowledge.html.KbHtmlCodec;
import com.ruoyi.knowledge.importing.domain.KbImportBatch;
import com.ruoyi.knowledge.importing.domain.KbImportIdentity;
import com.ruoyi.knowledge.importing.mapper.KbImportMapper;
import com.ruoyi.knowledge.importing.mapper.QuestionV2Mapper;
import com.ruoyi.knowledge.review.KbReviewLedger;
import com.ruoyi.knowledge.review.KbReviewProofs;
import com.ruoyi.knowledge.service.IKbQuestionService;
import com.ruoyi.knowledge.service.IKbSourceService;
import com.ruoyi.knowledge.storage.IKbAssetService;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.node.ObjectNode;

class QuestionV2WriterTest {
    @Test
    void newShortCalculationsPassTheRealGateAndRetainReasonsInDraftRecords() {
        var batches = mock(KbImportMapper.class);
        var persistence = mock(QuestionV2Mapper.class);
        var questions = mock(IKbQuestionService.class);
        var ledger = mock(KbReviewLedger.class);
        var codec = new KbHtmlCodec();
        var writer = new QuestionV2Writer(batches, persistence, questions, mock(IKbSourceService.class),
                mock(IKbAssetService.class), codec, mock(QuestionSharedContentService.class));
        var proofs = new KbReviewProofs(ledger, null, null, null, null, null, codec);
        var batch = new KbImportBatch();
        batch.setBatchId(1L);
        batch.setClaimToken("lease");
        batch.setCreateBy("teacher");
        when(batches.lockOwnedBatch(1L, "lease")).thenReturn(batch);
        when(batches.renewClaim(1L, "lease")).thenReturn(1);
        when(questions.createImportedQuestion(any())).thenAnswer(invocation -> {
            KbQuestion input = invocation.getArgument(0);
            proofs.validateNewUnit(input);
            input.setId(12L);
            input.setRowVersion(0L);
            input.setStatus("DRAFT");
            return input;
        });
        when(persistence.writeQuestion(eq(12L), eq(0L), anyString(), anyString(), isNull(), isNull()))
                .thenReturn(1);

        var record = (ObjectNode) QuestionV2Validator.JSON.readTree("""
                {"intent":"create","clientKey":"calc","creationKind":"AUTHORED","authorshipNote":"自主编写",
                 "stem":"1+2","stemHtml":"<p>1+2</p>",
                 "metadata":{"subject":"MATH","questionType":"CALCULATION","contentKind":"EXERCISE","kpIds":[]}}
                """);
        var evidence = QuestionV2Validator.JSON.createObjectNode();
        var missingReason = assertThrows(ServiceException.class,
                () -> writer.write(batch, 0, record, evidence, Map.of()));
        assertEquals(409, missingReason.getCode());
        assertTrue(missingReason.getMessage().contains("shortCalculationReason"));
        record.put("shortCalculationReason", "保留原件的独立算式");
        assertEquals("SUCCESS", writer.write(batch, 1, record, evidence, Map.of()).getStatus());
        record.put("shortCalculationReason", "原件本来只有两小题");
        ((ObjectNode) record.path("metadata")).put("unitKind", "GROUP");
        var items = record.putArray("items");
        for (int i = 1; i <= 2; i++) {
            items.addObject().put("key", "calc-" + i).put("questionType", "CALCULATION")
                    .put("stem", "3+" + i).put("stemHtml", "<p>3+" + i + "</p>");
        }
        assertEquals("SUCCESS", writer.write(batch, 2, record, evidence, Map.of()).getStatus());
        var storedPayloads = ArgumentCaptor.forClass(String.class);
        verify(persistence, times(2)).writeQuestion(eq(12L), eq(0L), storedPayloads.capture(), anyString(), isNull(), isNull());
        var storedSingle = QuestionV2Validator.JSON.readTree(storedPayloads.getAllValues().get(0));
        var storedGroup = QuestionV2Validator.JSON.readTree(storedPayloads.getAllValues().get(1));
        assertEquals("保留原件的独立算式", storedSingle.path("shortCalculationReason").asString());
        assertEquals("原件本来只有两小题", storedGroup.path("shortCalculationReason").asString());
        assertFalse(storedSingle.has("items"));
        assertEquals(2, storedGroup.path("items").size());
        assertEquals("DRAFT", storedSingle.path("status").asString());
        assertEquals("DRAFT", storedGroup.path("status").asString());
        verifyNoInteractions(ledger);
    }

    @Test
    void patchPreservesExactCoefficientOrClearsItExplicitly() {
        var batches = mock(KbImportMapper.class);
        var persistence = mock(QuestionV2Mapper.class);
        var questions = mock(IKbQuestionService.class);
        var writer = new QuestionV2Writer(batches, persistence, questions, mock(IKbSourceService.class),
                mock(IKbAssetService.class), new KbHtmlCodec(), mock(QuestionSharedContentService.class));
        var batch = new KbImportBatch();
        batch.setBatchId(1L);
        batch.setClaimToken("lease");
        batch.setCreateBy("teacher");
        when(batches.lockOwnedBatch(1L, "lease")).thenReturn(batch);
        when(batches.renewClaim(1L, "lease")).thenReturn(1);
        var old = new KbQuestion();
        old.setId(12L);
        old.setRowVersion(3L);
        old.setKpIds(List.of());
        old.setStatus("DRAFT");
        old.setCreationKind("EXTRACTED");
        old.setV2RecordJson("""
                {"creationKind":"EXTRACTED","stem":"1+2","stemHtml":"<p>1+2</p>",
                 "metadata":{"subject":"MATH","questionType":"FILL","contentKind":"EXERCISE",
                  "difficulty":"EASY","kpIds":[],"difficultyCoefficient":0.12345678901234568}}
                """);
        String exact = "0.123456789012345678901234567890123456789";
        old.setStoredDifficultyCoefficient(exact);
        old.includeReadRecord();
        assertEquals(exact, old.getQuestionV2().getJSONObject("metadata").getBigDecimal("difficultyCoefficient").toString());
        when(questions.get(12L)).thenReturn(old);
        var saved = new KbQuestion();
        saved.setId(12L);
        saved.setRowVersion(4L);
        saved.setStatus("DRAFT");
        when(questions.updateImportedQuestion(any())).thenReturn(saved);
        when(persistence.writeQuestion(eq(12L), eq(4L), anyString(), anyString(), isNull(), isNull())).thenReturn(1);
        var patch = (ObjectNode) QuestionV2Validator.JSON.readTree("""
                {"intent":"update","clientKey":"test","questionId":"12","rowVersion":"3","metadata":{"title":"修订"}}
                """);
        var evidence = QuestionV2Validator.JSON.createObjectNode();
        writer.write(batch, 0, patch, evidence, Map.of());
        ((ObjectNode) patch.get("metadata")).putNull("difficultyCoefficient");
        writer.write(batch, 1, patch, evidence, Map.of());
        var inputs = ArgumentCaptor.forClass(KbQuestion.class);
        verify(questions, times(2)).updateImportedQuestion(inputs.capture());
        assertEquals(exact, inputs.getAllValues().get(0).getStoredDifficultyCoefficient());
        assertTrue(inputs.getAllValues().get(1).isDifficultyCoefficientSpecified());
        assertNull(inputs.getAllValues().get(1).getDifficultyCoefficient());
        var payloads = ArgumentCaptor.forClass(String.class);
        verify(persistence, times(2)).writeQuestion(eq(12L), eq(4L), payloads.capture(), anyString(), isNull(), isNull());
        assertEquals(exact, QuestionV2Validator.JSON.readTree(payloads.getAllValues().get(0))
                .at("/metadata/difficultyCoefficient").decimalValue().toString());
        assertFalse(QuestionV2Validator.JSON.readTree(payloads.getAllValues().get(1)).get("metadata")
                .has("difficultyCoefficient"));
    }

    @Test
    void deriveStoresIndependentRelationAndKeepsDetailsInIdempotencyCheck() {
        var batches = mock(KbImportMapper.class);
        var persistence = mock(QuestionV2Mapper.class);
        var questions = mock(IKbQuestionService.class);
        var writer = new QuestionV2Writer(batches, persistence, questions, mock(IKbSourceService.class),
                mock(IKbAssetService.class), new KbHtmlCodec(), mock(QuestionSharedContentService.class));
        var batch = new KbImportBatch();
        batch.setBatchId(1L);
        batch.setClaimToken("test-claim");
        batch.setCreateBy("admin-test");
        when(batches.lockOwnedBatch(1L, "test-claim")).thenReturn(batch);
        when(batches.renewClaim(1L, "test-claim")).thenReturn(1);

        var record = QuestionV2Validator.JSON.createObjectNode();
        record.put("intent", "derive");
        record.put("clientKey", "test-variant");
        record.put("creationKind", "DERIVED");
        record.put("parentId", "40");
        record.put("expectedParentRowVersion", "3");
        record.put("expectedParentContentHash", "a".repeat(64));
        record.put("stem", "计算 3+5");
        record.put("stemHtml", "<p>计算 3+5</p>");
        record.put("shortCalculationReason", "保留原母题的单式结构");
        var metadata = record.putObject("metadata");
        metadata.put("subject", "MATH");
        var coefficient = new java.math.BigDecimal("0.123456789012345678901234567890123456789");
        metadata.put("difficultyCoefficient", coefficient);
        metadata.put("questionType", "CALCULATION");
        metadata.put("contentKind", "EXERCISE");
        var details = record.putObject("derivation");
        details.put("operation", "NUMBER").put("variantType", "NUMERIC");
        metadata.put("difficultyLevel", 4).put("difficultySource", "AUTHOR_ESTIMATE");
        metadata.putArray("methods").addObject().put("name", "加法").put("role", "MAIN").put("methodCode", "ADDITION");
        details.put("changeNote", "改用数字 3、5");
        details.put("preservedNote", "保留加法");
        details.putArray("auxiliaryParentIds").add("41");

        var child = new KbQuestion();
        child.setId(42L);
        child.setRowVersion(0L);
        child.setStatus("DRAFT");
        when(questions.deriveImportedQuestion(eq(40L), any(), eq(List.of(41L)), eq("NUMBER"),
                eq("改用数字 3、5"), eq("保留加法"))).thenReturn(child);
        when(persistence.writeQuestion(eq(42L), eq(0L), anyString(), anyString(), anyString(), isNull()))
                .thenReturn(1);

        var evidence = QuestionV2Validator.JSON.createObjectNode();
        assertEquals("SUCCESS", writer.write(batch, 0, record, evidence, Map.of()).getStatus());
        var input = ArgumentCaptor.forClass(KbQuestion.class);
        verify(questions).deriveImportedQuestion(eq(40L), input.capture(), eq(List.of(41L)), eq("NUMBER"),
                eq("改用数字 3、5"), eq("保留加法"));
        assertEquals(coefficient, input.getValue().getDifficultyCoefficient());
        assertEquals(3L, input.getValue().getExpectedParentRowVersion());
        assertEquals("a".repeat(64), input.getValue().getExpectedParentContentHash());
        assertEquals("保留原母题的单式结构", input.getValue().getShortCalculationReason());
        var serialized = ArgumentCaptor.forClass(String.class);
        var legacyMethods = ArgumentCaptor.forClass(String.class);
        verify(persistence).writeQuestion(eq(42L), eq(0L), serialized.capture(), anyString(), legacyMethods.capture(), isNull());
        var stored = QuestionV2Validator.JSON.readTree(serialized.getValue());
        assertEquals("DERIVED", stored.path("creationKind").asString());
        assertEquals(coefficient, stored.at("/metadata/difficultyCoefficient").decimalValue());
        assertFalse(stored.has("expectedParentContentHash"));
        assertFalse(stored.has("expectedParentRowVersion"));
        assertFalse(stored.has("parentId"));
        assertEquals("NUMERIC", stored.at("/derivation/variantType").asString());
        assertEquals("ADDITION", stored.at("/metadata/methods/0/methodCode").asString());
        assertEquals(4, stored.at("/metadata/difficultyLevel").intValue());
        var legacy = QuestionV2Validator.JSON.readTree(legacyMethods.getValue());
        assertEquals("加法", legacy.at("/0/name").asString());
        assertFalse(legacy.at("/0").has("methodCode"));
        assertEquals("保留原母题的单式结构", stored.path("shortCalculationReason").asString());

        var identity = ArgumentCaptor.forClass(KbImportIdentity.class);
        verify(batches).insertIdentity(identity.capture());
        when(batches.selectIdentity("admin-test", "test-variant")).thenReturn(identity.getValue());
        when(questions.get(42L)).thenReturn(child);
        assertEquals("REUSED", writer.write(batch, 1, record, evidence, Map.of()).getStatus());
        ((ObjectNode) record.get("derivation")).put("changeNote", "换另一份说明");
        assertEquals(409, assertThrows(ServiceException.class,
                () -> writer.write(batch, 2, record, evidence, Map.of())).getCode());
        ((ObjectNode) record.get("derivation")).put("changeNote", "改用数字 3、5");
        record.put("shortCalculationReason", "另一个原因");
        assertEquals(409, assertThrows(ServiceException.class,
                () -> writer.write(batch, 3, record, evidence, Map.of())).getCode());
        verify(persistence, times(1)).writeQuestion(anyLong(), anyLong(), anyString(), anyString(), anyString(), isNull());
    }
}
