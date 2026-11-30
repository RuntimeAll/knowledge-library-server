package com.ruoyi.knowledge.productlibrary;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;

/** Main deliverables and their fixed file composition; legacy product IDs remain immutable. */
public final class ProductLibraryModels {
    private ProductLibraryModels() { }
    public record ContentFile(String id, String productId, String role, String answerForId,
            String assetId, String fileName, String contentType, long size, String sha256,
            Integer pageCount, boolean available) { }
    public record WorkSummary(String id, String title, String subject, String resourceType,
            String currentVersionId, int currentVersionNo, String mainProductId,
            List<String> contentTypes, int fileCount, int relatedCount, long updatedAt) { }
    public record Page(List<WorkSummary> rows, long total, int pageNum, int pageSize) { }
    public record VersionView(String id, String workId, int versionNo, String status,
            List<ContentFile> files, long createdAt, String note) { }
    public record VersionSummary(String versionId, String workId, int versionNo, String state, long createdAt, String note) { }
    public record VersionPage(List<VersionSummary> rows, long total, int pageNum, int pageSize) { }
    public record Origin(String taskId, String submissionId, int revision, String executionId, Integer attemptNo,
            String resultId, int resultVersion, String manifestHash, long createdAt) { }
    public record OriginPage(List<Origin> rows, long total, int pageNum, int pageSize, String provenanceStatus, String diagnostic) { }
    public record RelationView(String relationId, String workId, String title, String type,
            String baseVersionId, int currentVersionNo, String direction) { }
    public record WorkDetail(String id, String title, String subject, String resourceType,
            String rowVersion, VersionView currentVersion, List<RelationView> related) { }
    public record FileInput(@NotBlank @Pattern(regexp="[0-9]{1,20}") String productId,
            @NotBlank @Pattern(regexp="MAIN|ANSWER_INLINE|ANSWER_ONLY|SOURCE|ATTACHMENT") String role,
            @Min(1) Integer pageCount) { }
    public record Register(@NotBlank @Pattern(regexp="[A-Za-z0-9_.:-]{1,128}") String operationKey,
            String workId, String expectedRowVersion,
            @NotBlank @Pattern(regexp="[0-9]{1,20}") String mainProductId,
            @NotEmpty @Size(max=100) List<@Valid FileInput> files, @Size(max=2000) String note) { }
    public record Relate(@NotBlank @Pattern(regexp="[A-Za-z0-9_.:-]{1,128}") String operationKey,
            @NotBlank String expectedRowVersion, @NotBlank String workId,
            @NotBlank @Pattern(regexp="RELATED|DERIVED") String type,
            String baseVersionId, @Size(max=2000) String note) { }
    public record Reconcile(@Pattern(regexp="[0-9]{1,20}") String afterRootId,
            @Min(1) @Max(100) Integer limit) { }
    public record ReconcileResult(int processed, int created, int updated, int pendingAnswers,
            String nextRootId, boolean hasMore) { }
}
