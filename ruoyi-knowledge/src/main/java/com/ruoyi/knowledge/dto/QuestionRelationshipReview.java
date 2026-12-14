package com.ruoyi.knowledge.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.ruoyi.common.exception.ServiceException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

public record QuestionRelationshipReview(boolean missingKp, boolean missingPrimary, boolean needsReview,
        boolean missingContentRevision, List<String> reasons,
        @JsonInclude(JsonInclude.Include.NON_NULL) String missingKnowledgePointReason) {
    private static final Set<String> FILTERS = Set.of("MISSING_KP", "MISSING_PRIMARY",
            "MISSING_CONTENT_REVISION", "NEEDS_REVIEW");

    public static void validateFilter(String filter) {
        if (filter != null && !FILTERS.contains(filter)) {
            throw new ServiceException("relationshipIssue 无效", 400);
        }
    }

    public static QuestionRelationshipReview from(boolean missingKp, boolean hasPrimary, Long revision, String reason) {
        var reasons = new ArrayList<String>();
        boolean missingPrimary = !missingKp && !hasPrimary;
        if (missingKp) {
            reasons.add("MISSING_KP");
        }
        if (missingPrimary) {
            reasons.add("MISSING_PRIMARY");
        }
        if (revision == null) {
            reasons.add("MISSING_CONTENT_REVISION");
        }
        return new QuestionRelationshipReview(missingKp, missingPrimary, !reasons.isEmpty(), revision == null,
                List.copyOf(reasons), missingKp ? reason : null);
    }
}
