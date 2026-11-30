package com.ruoyi.knowledge.clienttask;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;

/** Phone transport objects; execution credentials occur only in worker requests/assignment. */
public final class ClientTaskModels {
    private ClientTaskModels() { }
    public record Attachment(@NotBlank @Pattern(regexp="[0-9]{1,20}") String assetId,
            @Min(1) int order, @Size(max=1000) String selectionNote) { }
    public record Templates(@Pattern(regexp="[0-9]{1,20}") String layoutVersionId,
            @Pattern(regexp="[0-9]{1,20}") String taskRuleVersionId) { }
    public record ModeOptions(Integer questionsPerCopy, Integer copyCount, Integer originalCount,
            Integer variantCount, Integer extensionCount, @Size(max=80) String studentLabel) { }
    public record Config(@NotBlank String schemaVersion,
            @Pattern(regexp="PRACTICE|VARIANT|INTAKE|ERROR_COLLECTION") @NotNull String mode,
            @Size(max=80) String title, @Size(max=4000) String requirements,
            @Pattern(regexp="MATH|SCIENCE") @NotNull String subject,
            @Pattern(regexp="[A-Z][A-Z0-9_]{0,63}") @NotNull String exerciseTypeCode,
            @Valid Templates templates, boolean includeAnswer,
            @Size(max=100) @Valid List<Attachment> attachments, @Size(max=1000) String selectionNote,
            @NotNull @Valid ModeOptions modeOptions) { }
    public record Submit(@NotBlank @Pattern(regexp="[A-Za-z0-9_.:-]{1,128}") String operationKey,
            @Valid @NotNull Config config, String workOrderId, Integer baseRevision) { }
    public record Receipt(String workOrderId, String submissionId, String executionId,
            int revision, String status, boolean reused) { }
    public record TaskSummary(String id, String displayTitle, String mode, String status,
            String rowVersion, int revision, String currentSubmissionId, long createdAt, long updatedAt) { }
    public record Page(List<TaskSummary> rows, long total, int pageNum, int pageSize) { }
    public record TaskDetail(String id, String displayTitle, String mode, String status,
            String rowVersion, int revision, String currentSubmissionId, long createdAt, long updatedAt,
            Config configSnapshot, String stageMessage, List<ResultView> results) { }
    public record ResultSummary(String message, int questionCount, int sourceCount) { }
    public record FileView(String id, String sheetId, int copyIndex, String role, String fileName,
            String contentType, long size, String sha256, Integer pageCount, boolean available) { }
    public record ResultView(String id, String submissionId, int resultVersion, String state,
            ResultSummary summary, List<FileView> files) { }
    public record Claim(@NotBlank @Pattern(regexp="[A-Za-z0-9_.:-]{1,128}") String executorId,
            @NotEmpty @Size(max=4) List<@Pattern(regexp="PRACTICE|VARIANT|INTAKE|ERROR_COLLECTION") String> modes) { }
    public record Lease(@NotBlank String executorId, @Min(1) long epoch, @NotBlank String leaseToken) {
        @Override public String toString() { return "Lease[executorId=" + executorId + ", epoch=" + epoch + ", leaseToken=REDACTED]"; }
    }
    public record Assignment(String executionId, String workOrderId, String submissionId,
            int revision, String inputHash, Config config, Lease lease, long leaseUntil,
            long nextSequence) { }
    public record OutputFile(@NotBlank String sheetId, @Min(1) int copyIndex,
            @Pattern(regexp="STUDENT|TEACHER|ANSWER") @NotNull String role,
            @NotBlank @Pattern(regexp="[0-9]{1,20}") String productId,
            @Min(1) Integer pageCount) { }
    public record Completion(@Size(max=1000) String message, @Min(1) Integer exerciseCount,
            @NotNull @Size(max=1000) List<@Pattern(regexp="[0-9]{1,20}") String> questionIds,
            @NotNull @Size(max=100) List<@Pattern(regexp="[0-9]{1,20}") String> sourceIds,
            @NotNull @Size(max=200) @Valid List<OutputFile> files) { }
    public record Event(@NotNull @Valid Lease lease,
            @NotBlank @Pattern(regexp="[A-Za-z0-9_.:-]{1,128}") String eventKey,
            @Min(1) long sequence,
            @Pattern(regexp="PROGRESS|WAITING_INPUT|FAILED|COMPLETED") @NotNull String type,
            @Size(max=1000) String message, @Valid Completion result) { }
    public record EventReceipt(String executionId, String eventKey, String decision,
            long lastAppliedSequence, String status, String resultId) { }
}
