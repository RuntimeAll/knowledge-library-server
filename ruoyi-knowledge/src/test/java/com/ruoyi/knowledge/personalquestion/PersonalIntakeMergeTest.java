package com.ruoyi.knowledge.personalquestion;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.importing.QuestionSharedContentService;
import com.ruoyi.knowledge.mapper.PersonalQuestionMapper;
import com.ruoyi.knowledge.personalquestion.PersonalQuestionModels.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class PersonalIntakeMergeTest {
    private final PersonalQuestionMapper mapper = mock(PersonalQuestionMapper.class);
    private final PersonalIntakeWriter writer = new PersonalIntakeWriter(mapper, mock(QuestionSharedContentService.class));
    private static final String STEM = "<p>2+3</p>";
    private static Content content(String stem, String answer, String analysis) {
        return new Content("题", stem, "2+3", answer, analysis);
    }
    private static CopyRow row(String answer, String analysis) {
        return new CopyRow(7, null, 2, "题", "MATH", "FILL", STEM, answer, analysis, null, null, 9L, false, false);
    }

    @Test
    void sameStemIncludesSubjectAndTypeButNotAnswerOrAnalysis() {
        var empty = content(STEM, null, null);
        var solved = content(STEM, "5", "相加");
        var hash = PersonalIntakeContent.fingerprint("MATH", "FILL", empty);
        assertEquals(hash, PersonalIntakeContent.fingerprint("MATH", "FILL", solved));
        assertNotEquals(hash, PersonalIntakeContent.fingerprint("MATH", "SINGLE", solved));
        assertNotEquals(hash, PersonalIntakeContent.fingerprint("SCIENCE", "FILL", solved));
        assertNotEquals(hash, PersonalIntakeContent.fingerprint("MATH", "FILL", content("<p>2-3</p>", null, null)));
    }

    @Test
    void repeatedInputEnrichesOnceAndNeverErasesOrSplicesDifferentAnswers() {
        var complete = content(STEM, "5", "相加");
        assertEquals(complete, PersonalIntakeWriter.filled(row(null, null), complete));
        assertEquals(complete, PersonalIntakeWriter.filled(row("5", null), complete));
        assertEquals(complete, PersonalIntakeWriter.filled(row("5", "相加"), content(STEM, null, null)));
        assertEquals(complete, PersonalIntakeWriter.filled(row("5", "相加"), content(STEM, "8", "冲突")));
        assertNull(PersonalIntakeWriter.filled(row("8", null), complete).analysisHtml());
    }

    @Test
    void childIdentitySeparatesParentNamespaces() {
        var json = JsonMapper.builder().build();
        var data = content(STEM, "5", null);
        var source = json.createObjectNode();
        var original = PersonalIntakeWriter.identity("MATH", "FILL", data, source);
        var child = PersonalIntakeWriter.identity("MATH", "FILL", data, source.put("personalParentId", "7"));
        assertNotEquals(original, child);
        assertNotEquals(child, PersonalIntakeWriter.identity("MATH", "FILL", data, source.put("personalParentId", "8")));
        assertNotEquals(child, PersonalIntakeWriter.identity("MATH", "FILL", data,
                json.createObjectNode().put("publicParentId", "7")));
    }

    @Test
    void rejectStaleForeignAndUnrelatedParentsBeforeWrite() {
        var ref = JsonMapper.builder().build().createObjectNode().put("role","paper-variants")
                .put("personalParentId","7").put("personalParentRowVersion","2").put("personalParentRevisionId","9")
                .put("sourceDigest", "a".repeat(64));
        var data = content("<p>7+8</p>", null, null);
        when(mapper.lockCopy(11, 7)).thenReturn(row("5", null));
        when(mapper.originalSources(11L, "a".repeat(64), 7L)).thenReturn(List.of());
        for (long owner : new long[]{11L, 12L}) {
            for (String rev : List.of("8", "9")) {
                ref.put("personalParentRevisionId", rev);
                var req = new Intake("key", ref.toString(), "题", "MATH", "FILL", data.stemHtml(), null, null);
                assertThrows(ServiceException.class, () -> writer.store(owner, req, data, "hash"));
            }
        }
        verify(mapper, never()).insertDirect(anyLong(), any(), any(), any(), any());
    }

    @Test
    void departedOrMismatchedSourcesNeverMerge() {
        var source = new Origin("old", "old", "h", 4L, 0L, 8L);
        var other = new Origin("new", "new", "h2", 5L, 0L, 9L);
        assertThrows(ServiceException.class, () -> writer.merge(11L, source, null));
        assertThrows(ServiceException.class, () -> writer.merge(11L, source, other));
        writer.merge(11L, source, source);
        verifyNoInteractions(mapper);
    }

    @Test
    void originalLookupRequiresAnExactDigest() {
        assertThrows(ServiceException.class, () -> PersonalIntakeWriter.digest("bad"));
        assertDoesNotThrow(() -> PersonalIntakeWriter.digest("f".repeat(64)));
    }
}
