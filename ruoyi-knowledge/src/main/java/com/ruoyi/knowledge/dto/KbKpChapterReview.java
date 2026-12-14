package com.ruoyi.knowledge.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

public record KbKpChapterReview(boolean missingChapter, boolean chapterConflict,
        @JsonInclude(JsonInclude.Include.NON_EMPTY) List<Issue> issues) {
    public record Issue(String code, String outlineId,
            @JsonInclude(JsonInclude.Include.NON_NULL) String nodeId) {}
}
