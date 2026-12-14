package com.ruoyi.knowledge.mapper;

import java.time.LocalDate;
import java.util.List;
import org.apache.ibatis.annotations.Param;

public interface KbAutomaticReviewMapper {
    record SourceEvidence(boolean rejected, boolean missingExamEvidence) {}
    record DeclaredSource(boolean rejected, boolean invalidAttachments, boolean missingExamOccurrence) {}

    boolean hasCommittedIntake(@Param("questionId") long questionId, @Param("actor") String actor,
            @Param("clientKey") String clientKey, @Param("notBefore") LocalDate notBefore);

    List<SourceEvidence> sourceEvidence(@Param("questionId") long questionId);

    DeclaredSource declaredSource(@Param("questionId") long questionId, @Param("sourceId") long sourceId);

    boolean hasPriorExactStem(@Param("questionId") long questionId, @Param("subject") String subject,
            @Param("stemHash") String stemHash);

    boolean currentRevisionExistedAt(@Param("questionId") long questionId, @Param("revisionId") long revisionId,
            @Param("rowVersion") long rowVersion);
}
