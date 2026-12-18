package com.ruoyi.knowledge.mapper;

import java.time.LocalDate;
import java.util.List;
import org.apache.ibatis.annotations.Param;

public interface KbAutomaticReviewMapper {
    record SourceEvidence(boolean rejected, boolean missingExamEvidence) {}
    record DeclaredSource(boolean rejected, boolean invalidAttachments, boolean missingExamOccurrence) {}
    record SharedRevision(long revisionId, long observedRowVersion, String snapshotJson, String createBy) {}
    record UpdateReceipt(long batchId, long itemId, int itemOrder, String clientKey, String idempotencyKey,
            long assetId, long fileSize, String assetSha256, String requestFingerprint, String testRunId) {}

    boolean hasCommittedIntake(@Param("questionId") long questionId, @Param("actor") String actor,
            @Param("clientKey") String clientKey, @Param("notBefore") LocalDate notBefore);

    List<SourceEvidence> sourceEvidence(@Param("questionId") long questionId);

    boolean hasLocatedOriginal(@Param("questionId") long questionId, @Param("requireCurrentStem") boolean requireCurrentStem);

    DeclaredSource declaredSource(@Param("questionId") long questionId, @Param("sourceId") long sourceId);

    boolean hasPriorExactStem(@Param("questionId") long questionId, @Param("subject") String subject,
            @Param("stemHash") String stemHash);

    boolean currentRevisionExistedAt(@Param("questionId") long questionId, @Param("revisionId") long revisionId,
            @Param("rowVersion") long rowVersion);

    List<SharedRevision> sharedRevisionChain(@Param("questionId") long questionId,
            @Param("baseVersion") long baseVersion, @Param("rowVersion") long rowVersion, @Param("limit") int limit);

    List<UpdateReceipt> committedUpdates(@Param("questionId") long questionId, @Param("actor") String actor,
            @Param("clientKeys") List<String> clientKeys, @Param("notBefore") LocalDate notBefore,
            @Param("limit") int limit);
}
