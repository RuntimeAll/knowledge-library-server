package com.ruoyi.knowledge.personalquestion;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.ruoyi.knowledge.dto.QuestionRelationshipReview;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDateTime;
import java.util.List;
import tools.jackson.databind.JsonNode;

public final class PersonalQuestionModels {

    private PersonalQuestionModels() {
    }

    public record Edit(
            @NotNull @Pattern(regexp = "(0|[1-9][0-9]{0,18})") String rowVersion,
            @NotNull @Size(max = 300) String title,
            @NotNull @Size(max = 65536) String stemHtml,
            @Size(max = 65536) String answerHtml,
            @Size(max = 65536) String analysisHtml) {
    }

    public record RelationshipEdit(
            @NotNull @Pattern(regexp = "(0|[1-9][0-9]{0,18})") String rowVersion,
            @NotNull @Pattern(regexp = "[1-9][0-9]{0,18}") String expectedContentRevisionId,
            @NotNull JsonNode metadata,
            @Size(max = 2000) String missingKnowledgePointReason) {}

    public record Page<T>(List<T> rows, long total, int code, String msg) {
        public Page(List<T> rows, long total) {
            this(rows, total, 200, "查询成功");
        }
    }

    public record Copy(
            String id, String sourceQuestionId, String rowVersion, String title,
            String subject, String questionType, String stemHtml, String answerHtml,
            String analysisHtml, List<String> assetIds, LocalDateTime createTime, LocalDateTime updateTime,
            @JsonInclude(JsonInclude.Include.NON_NULL) String contentRevisionId,
            @JsonInclude(JsonInclude.Include.NON_NULL) JsonNode questionV2,
            @JsonInclude(JsonInclude.Include.NON_NULL) JsonNode metadata,
            @JsonInclude(JsonInclude.Include.NON_EMPTY) List<ChapterName> chapterNames,
            QuestionRelationshipReview relationshipReview) {
    }

    public record Favorite(
            String id, String sourceQuestionId, boolean available, String title,
            String subject, String questionType, String stemHtml, LocalDateTime createTime) {
    }

    public record CopyRow(
            long id, long sourceQuestionId, long rowVersion, String title, String subject,
            String questionType, String stemHtml, String answerHtml, String analysisHtml,
            LocalDateTime createTime, LocalDateTime updateTime,
            Long contentRevisionId, boolean hasPoint, boolean hasPrimary) {
    }

    public record SnapshotRow(long revisionId, String snapshot) {
    }

    public record ChapterName(String id, String name, String outlineId) {
    }

    public record FavoriteRow(long sourceQuestionId, LocalDateTime createTime) {
    }

    public record AssetRef(long copyId, long assetId) {
    }

    public record Content(String title, String stemHtml, String stemText, String answerHtml, String analysisHtml) {
    }
}
