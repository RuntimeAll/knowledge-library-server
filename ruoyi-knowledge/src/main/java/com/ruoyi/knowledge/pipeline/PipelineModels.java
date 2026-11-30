package com.ruoyi.knowledge.pipeline;

import com.ruoyi.knowledge.review.KbCandidateProxy;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import jakarta.validation.Valid;
import java.util.ArrayList;
import java.util.List;

/** Server task authority; credentials and leases are never part of model input. */
public final class PipelineModels {
    private PipelineModels() { }
    public record Submission(@NotBlank @Pattern(regexp="[A-Za-z0-9_.:-]{1,128}") String submissionKey,
            @NotBlank @Pattern(regexp="[A-Za-z0-9_.:-]{1,128}") String workflowRegistrationKey,
            @NotBlank @Size(max=2097152) String inputJson,
            @NotBlank @Pattern(regexp="[a-f0-9]{64}") String inputSha256) { }
    public record Claim(@NotBlank @Pattern(regexp="[A-Za-z0-9_.:-]{1,128}") String workerId) { }
    public record Lease(@NotBlank String workerId, @NotBlank String leaseToken, @Min(1) long epoch) {
        @Override public String toString() { return "Lease[workerId=" + workerId + ", leaseToken=REDACTED, epoch=" + epoch + "]"; }
    }
    public record Control(@NotBlank @Pattern(regexp="[A-Za-z0-9_.:-]{1,128}") String requestId,
            @Min(1) long expectedVersion, @NotNull @Pattern(regexp="PAUSE|CONTINUE|CANCEL") String action) { }
    public record Progress(@NotNull @Valid Lease lease, @NotBlank @Size(max=2097152) String viewJson,
            @NotBlank @Pattern(regexp="[a-f0-9]{64}") String sha256) { }
    public record CandidateUpload(@NotNull @Valid Lease lease, @NotNull KbCandidateProxy.Candidate candidate) { }
    public record CandidatePointer(String candidateKey, String groupKey, String role, int revision,
            String candidateHash, long epoch) { }
    public record ControlReceipt(String requestId, String hash) { }
    public record View(String runId, String ownerUsername, String instanceId, long version, String state,
            long epoch, String workerId, long leaseUntil, String inputSha256, String progressJson) { }
    public record Page(List<View> rows, long total, int pageNum, int pageSize) { }
    public record Assignment(View task, Submission submission, Lease lease) { }
    public static class StoredJob {
        public String runId;
        public String ownerUsername;
        public String instanceId;
        public Submission submission;
        public long version = 1;
        public long epoch = 1;
        public String state = "QUEUED";
        public String workerId;
        public String leaseToken;
        public long leaseUntil;
        public String progressJson;
        public List<ControlReceipt> controls = new ArrayList<>();
        public List<CandidatePointer> candidates = new ArrayList<>();
        public View listView() {
            String summary = null;
            if (progressJson != null) {
                var progress = com.alibaba.fastjson2.JSON.parseObject(progressJson);
                summary = com.alibaba.fastjson2.JSONObject.of("runId", runId, "ownerUsername", ownerUsername,
                        "instanceId", instanceId, "status", progress.getString("status")).toJSONString();
            }
            return new View(runId, ownerUsername, instanceId, version, state, epoch,
                    workerId, leaseUntil, submission.inputSha256(), summary);
        }
        public View view() {
            return new View(runId, ownerUsername, instanceId, version, state, epoch,
                    workerId, leaseUntil, submission.inputSha256(), progressJson);
        }
    }
}
