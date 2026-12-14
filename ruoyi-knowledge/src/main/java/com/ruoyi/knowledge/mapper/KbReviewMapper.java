package com.ruoyi.knowledge.mapper;

import com.ruoyi.knowledge.review.ReviewModels;

import java.util.List;
import org.apache.ibatis.annotations.Param;

/** Review-specific bounded persistence, including dependency invalidation and current facts. */
public interface KbReviewMapper {
    List<ReviewModels.Fact> facts(Long questionId);
    List<ReviewModels.Fact> versionedFacts(Long questionId);
    boolean hasVersionedStamps(@Param("ids") List<Long> ids);

    static List<ReviewModels.Fact> currentFacts(KbReviewMapper mapper, Long id) {
        return mapper.hasVersionedStamps(List.of(id)) ? mapper.versionedFacts(id) : mapper.facts(id);
    }

    static List<Long> currentUsableIds(KbReviewMapper mapper, List<Long> ids, String approvalJson) {
        return ids.isEmpty() ? List.of() : mapper.hasVersionedStamps(ids)
                ? mapper.versionedUsableIds(ids, approvalJson) : mapper.usableIds(ids, approvalJson);
    }

    static List<Long> currentTeacherUsableIds(KbReviewMapper mapper, List<Long> ids, String approvalJson,
            boolean misiaiPublicationEnabled) {
        return ids.isEmpty() ? List.of() : mapper.hasVersionedStamps(ids)
                ? mapper.versionedTeacherUsableIds(ids, approvalJson, misiaiPublicationEnabled)
                : mapper.teacherUsableIds(ids, approvalJson, misiaiPublicationEnabled);
    }
    Long questionVersion(Long id);
    List<Long> relatedKpIds(Long id);
    List<Long> readyIds(@Param("ids") List<Long> ids);
    ReviewModels.Impact impact(Long questionId);
    int changeState(@Param("id") Long id, @Param("version") Long version,
            @Param("status") String status, @Param("actor") String actor);
    int invalidBindings(Long id);
    int invalidAssets(Long id);
    List<Long> impacted(@Param("kind") String kind, @Param("id") Long id, @Param("limit") int limit);
    List<Long> usableIds(@Param("ids") List<Long> ids, @Param("approvalJson") String approvalJson);
    List<Long> versionedUsableIds(@Param("ids") List<Long> ids, @Param("approvalJson") String approvalJson);
    List<Long> versionedTeacherUsableIds(@Param("ids") List<Long> ids, @Param("approvalJson") String approvalJson,
            @Param("misiaiPublicationEnabled") boolean misiaiPublicationEnabled);
    List<Long> teacherUsableIds(@Param("ids") List<Long> ids, @Param("approvalJson") String approvalJson,
            @Param("misiaiPublicationEnabled") boolean misiaiPublicationEnabled);
    int importIdentityMatches(ReviewModels.ImportBinding binding);
    int frozenParentMatches(@Param("questionId") Long questionId, @Param("parentId") Long parentId);
    List<com.ruoyi.knowledge.domain.KbOccurrence> candidateOccurrences(@Param("questionId") Long questionId,
            @Param("sourceId") String sourceId);
    int draft(@Param("ids") List<Long> ids, @Param("actor") String actor);
}
