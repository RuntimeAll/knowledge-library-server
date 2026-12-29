package com.ruoyi.knowledge.personalquestion;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.ruoyi.common.exception.ServiceException;
import jakarta.validation.constraints.NotBlank;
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

    public static final String INTAKE_KEY = "[A-Za-z0-9_:.-]{1,160}";
    private static final String CODE = "[A-Za-z][A-Za-z0-9_]{0,39}";
    static final int MAX_HTML = 1_048_576;

    public record Intake(
            @NotNull @Pattern(regexp = INTAKE_KEY) String sourceKey,
            @NotBlank @Size(max = 1000) String sourceRef,
            @NotBlank @Size(max = 300) String title,
            @NotNull @Pattern(regexp = CODE) String subject,
            @NotNull @Pattern(regexp = CODE) String questionType,
            @NotBlank @Size(max = MAX_HTML) String stemHtml,
            @Size(max = MAX_HTML) String answerHtml,
            @Size(max = MAX_HTML) String analysisHtml) {
        @JsonAnySetter
        public void rejectUnknown(String field, Object value) {
            throw new ServiceException("个人题不接受额外字段", 400);
        }
    }

    public record Origin(String sourceKey, String sourceRef, String requestHash,
                         Long copyId, long copyVersion, long revisionId) {
    }

    public record Edit(
            @NotNull @Pattern(regexp = "(0|[1-9][0-9]{0,18})") String rowVersion,
            @NotNull @Size(max = 300) String title,
            @NotNull @Size(max = MAX_HTML) String stemHtml,
            @Size(max = MAX_HTML) String answerHtml,
            @Size(max = MAX_HTML) String analysisHtml) {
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
            long id, Long sourceQuestionId, long rowVersion, String title, String subject,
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
