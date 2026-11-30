package com.ruoyi.knowledge.taskcenter;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.util.List;

/** A complete set of already uploaded files for one frozen execution. */
public record TaskCenterTeachingArchiveRequest(
        @NotNull @Valid TaskCenterModels.Lease lease,
        @NotNull @Pattern(regexp = "[a-f0-9]{64}") String inputHash,
        @NotNull @Pattern(regexp = "[a-f0-9]{64}") String resolvedInputHash,
        @NotEmpty @Size(max = 3) List<@NotNull @Valid FileInput> files) {
    public record FileInput(
            @NotNull @Pattern(regexp = "[A-Za-z0-9_-]{1,36}") String fileId,
            @NotNull @Pattern(regexp = "[1-9][0-9]{0,18}") String assetId,
            @NotNull @Pattern(regexp = "STUDENT|TEACHER|ANSWER") String role,
            @NotNull @Pattern(regexp = "[a-f0-9]{64}") String sha256,
            @NotNull @Positive Long size,
            @Positive Integer pageCount,
            @Pattern(regexp = "[A-Za-z0-9_-]{1,36}") String answerForFileId) { }
}
