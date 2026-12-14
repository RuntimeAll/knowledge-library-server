package com.ruoyi.knowledge.review;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.ruoyi.knowledge.domain.KbQuestion;
import com.ruoyi.knowledge.importing.QuestionSharedContentService;
import com.ruoyi.knowledge.mapper.KbAutomaticReviewMapper;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class KbAutomaticReviewQualificationTest {
    private final KbAutomaticReviewMapper mapper = mock(KbAutomaticReviewMapper.class);
    private final QuestionSharedContentService shared = mock(QuestionSharedContentService.class);
    private final KbAutomaticReviewQualification qualification =
            new KbAutomaticReviewQualification(mapper, shared, "2026-12-14");

    @Test void legacyShapeStopsBeforeLookingUpIntake() {
        KbQuestion legacy = question("AUTHORED", null);
        assertEquals(List.of("AUTO_INTAKE_ORIGIN"), failures(legacy));
        verifyNoInteractions(mapper);
    }

    @Test void newAuthorSubmissionReportsSeparateRejectionExamAndDuplicateChecks() {
        var authored = question("AUTHORED", """
                {"schemaVersion":"kb-question-records/v2","authorshipNote":"课堂原创"}
                """);
        approveOrigin();
        when(mapper.sourceEvidence(10L)).thenReturn(List.of(new KbAutomaticReviewMapper.SourceEvidence(true, true)));
        when(mapper.hasPriorExactStem(10L, "MATH", "stem")).thenReturn(true);
        assertEquals(List.of("AUTO_SOURCE_REJECTED", "AUTO_EXAM_EVIDENCE", "AUTO_DUPLICATE"), failures(authored));
    }

    @Test void extractionWithoutLinkedSourceStillNeedsRecordedLocationAndEveryDeclaredFigure() {
        var extracted = question("EXTRACTED", """
                {"schemaVersion":"kb-question-records/v2","sourceSnapshot":{"intakeEvidence":
                  {"sourceRef":{"input":"worksheet.pdf","locator":"第 1 页第 3 题"},"sourceHasFigure":true}}}
                """);
        approveOrigin();
        assertEquals(List.of("AUTO_SOURCE"), failures(extracted));
        extracted.setHasImage(true);
        assertEquals(List.of(), failures(extracted));
    }

    @Test void claimedSourceReadsCurrentRegistryWithoutRequiringOrdinaryOccurrence() {
        var extracted = question("EXTRACTED", """
                {"schemaVersion":"kb-question-records/v2","sourceSnapshot":{"sourceId":"20","intakeEvidence":
                  {"sourceRef":{"input":"textbook.pdf","locator":"第 1 页第 3 题"},"sourceHasFigure":false}}}
                """);
        approveOrigin();
        assertEquals(List.of("AUTO_SOURCE_RECORD"), failures(extracted));
        when(mapper.declaredSource(10L, 20L)).thenReturn(new KbAutomaticReviewMapper.DeclaredSource(false, true, false));
        assertEquals(List.of("AUTO_SOURCE_RECORD"), failures(extracted));
        when(mapper.declaredSource(10L, 20L)).thenReturn(new KbAutomaticReviewMapper.DeclaredSource(true, false, true));
        assertEquals(List.of("AUTO_SOURCE_REJECTED", "AUTO_EXAM_EVIDENCE"), failures(extracted));
        when(mapper.declaredSource(10L, 20L)).thenReturn(new KbAutomaticReviewMapper.DeclaredSource(false, false, false));
        assertEquals(List.of(), failures(extracted));
    }

    private void approveOrigin() {
        when(mapper.hasCommittedIntake(10L, "production-lane", "client-a", LocalDate.of(2026, 12, 14)))
                .thenReturn(true);
    }

    private List<String> failures(KbQuestion value) {
        return qualification.checks(value, "production-lane", "client-a").stream()
                .filter(check -> !check.passed()).map(ReviewModels.Check::code).toList();
    }

    private static KbQuestion question(String kind, String record) {
        var question = new KbQuestion();
        question.setId(10L);
        question.setSubject("MATH");
        question.setStemHash("stem");
        question.setCreationKind(kind);
        question.setV2RecordJson(record);
        return question;
    }
}
