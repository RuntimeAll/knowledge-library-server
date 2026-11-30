package com.ruoyi.knowledge.dto;

import com.ruoyi.knowledge.catalog.KbProductQuestionRef;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.util.List;

/** One complete shared teaching product. IDs retain string precision across the Web/worker boundary. */
public record KbAgentProductCompositionRequest(
        @NotBlank @Pattern(regexp = "[A-Za-z0-9_.:-]{1,128}") String externalKey,
        @NotBlank @Size(max = 40) String subject,
        @NotBlank @Size(max = 40) String resourceType,
        @Size(max = 64) String priorWorkId,
        @Size(max = 64) String priorVersionId,
        @Size(max = 2000) String note,
        @NotEmpty @Size(max = 12) List<@NotNull @Valid FileInput> files,
        @Size(max = 1000) List<@NotNull @Valid KbProductQuestionRef> questionRefs) {
    public record FileInput(
            @NotBlank @Pattern(regexp = "[1-9][0-9]{0,18}") String assetId,
            @NotBlank @Size(max = 300) String title,
            @NotBlank @Pattern(regexp = "MAIN|ANSWER_INLINE|ANSWER_ONLY|SOURCE|ATTACHMENT") String role,
            @Pattern(regexp = "STUDENT|TEACHER|COMBINED|INLINE_ANSWER|ANSWER_ONLY") String audienceRole,
            @Positive Integer pageCount,
            @Pattern(regexp = "[1-9][0-9]{0,18}") String previousProductId,
            @NotBlank @Pattern(regexp = "[0-9a-f]{64}") String sha256,
            @NotNull @Positive Long size) { }
}
