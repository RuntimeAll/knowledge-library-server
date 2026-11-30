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
    void deriveStoresIndependentRelationAndKeepsDetailsInIdempotencyCheck() {
        var batches = mock(KbImportMapper.class);
        var persistence = mock(QuestionV2Mapper.class);
        var questions = mock(IKbQuestionService.class);
        var writer = new QuestionV2Writer(batches, persistence, questions, mock(IKbSourceService.class),
                mock(IKbAssetService.class), new KbHtmlCodec());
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
        var metadata = record.putObject("metadata");
        metadata.put("subject", "MATH");
        metadata.put("questionType", "CALCULATION");
        metadata.put("contentKind", "EXERCISE");
        var details = record.putObject("derivation");
        details.put("operation", "NUMBER");
        details.put("changeNote", "改用数字 3、5");
        details.put("preservedNote", "保留加法");
        details.putArray("auxiliaryParentIds").add("41");

        var child = new KbQuestion();
        child.setId(42L);
        child.setRowVersion(0L);
        child.setStatus("DRAFT");
        when(questions.deriveImportedQuestion(eq(40L), any(), eq(List.of(41L)), eq("NUMBER"),
                eq("改用数字 3、5"), eq("保留加法"))).thenReturn(child);
        when(persistence.writeQuestion(eq(42L), eq(0L), anyString(), anyString(), isNull(), isNull()))
                .thenReturn(1);

        var evidence = QuestionV2Validator.JSON.createObjectNode();
        assertEquals("SUCCESS", writer.write(batch, 0, record, evidence, Map.of()).getStatus());
        var input = ArgumentCaptor.forClass(KbQuestion.class);
        verify(questions).deriveImportedQuestion(eq(40L), input.capture(), eq(List.of(41L)), eq("NUMBER"),
                eq("改用数字 3、5"), eq("保留加法"));
        assertEquals(3L, input.getValue().getExpectedParentRowVersion());
        assertEquals("a".repeat(64), input.getValue().getExpectedParentContentHash());
        var serialized = ArgumentCaptor.forClass(String.class);
        verify(persistence).writeQuestion(eq(42L), eq(0L), serialized.capture(), anyString(), isNull(), isNull());
        var stored = QuestionV2Validator.JSON.readTree(serialized.getValue());
        assertEquals("DERIVED", stored.path("creationKind").asString());
        assertTrue(QuestionV2Validator.DERIVATION_FIELDS.stream().noneMatch(stored::has));

        var identity = ArgumentCaptor.forClass(KbImportIdentity.class);
        verify(batches).insertIdentity(identity.capture());
        when(batches.selectIdentity("admin-test", "test-variant")).thenReturn(identity.getValue());
        when(questions.get(42L)).thenReturn(child);
        assertEquals("REUSED", writer.write(batch, 1, record, evidence, Map.of()).getStatus());
        ((ObjectNode) record.get("derivation")).put("changeNote", "换另一份说明");
        assertEquals(409, assertThrows(ServiceException.class,
                () -> writer.write(batch, 2, record, evidence, Map.of())).getCode());
        verify(persistence, times(1)).writeQuestion(anyLong(), anyLong(), anyString(), anyString(), isNull(), isNull());
    }
}
