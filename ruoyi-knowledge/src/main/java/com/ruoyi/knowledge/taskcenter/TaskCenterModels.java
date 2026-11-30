package com.ruoyi.knowledge.taskcenter;

import com.alibaba.fastjson2.JSONObject;
import com.alibaba.fastjson2.annotation.JSONField;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.List;

/** Explicit task-center transport; JSON objects are frozen schema-bound content, never database facades. */
public final class TaskCenterModels {
    private TaskCenterModels() { }
    public record SkillRef(String skillId, String skillVersion) { }
    public record InputAsset(String assetId, int order, String selectionNote) { }
    public record InputFile(String assetId, int order, String name, String contentType, long size, String sha256, String selectionNote) { }
    public record ReferenceFile(String referenceId, String sourceKind, String assetId, String resourceKey,
            String name, String contentType, long size, String sha256) { }
    public record Deliverable(String key, String kind, String role, String format, String answerFor) { }
    public record Spec(String type, String taskType, SkillRef skillRef, String title, String requirements,
            JSONObject parameters, Object taskTemplateRef, String layoutVersionId,
            List<InputAsset> attachments, List<Deliverable> deliverables,
            @JsonIgnore @JSONField(serialize=false) JSONObject raw) {
        @JsonCreator(mode=JsonCreator.Mode.DELEGATING)
        public static Spec fromJson(JSONObject value) {
            return new Spec(value.getString("type"), value.getString("taskType"), value.getObject("skillRef", SkillRef.class),
                    value.getString("title"), value.getString("requirements"), value.getJSONObject("parameters"),
                    value.get("taskTemplateRef"), value.getString("layoutVersionId"),
                    value.getList("attachments", InputAsset.class), value.getList("deliverables", Deliverable.class), value);
        }
    }
    public record DraftRef(String draftId, int draftRevision, String proposalHash, String expectedRowVersion) { }
    public record ProductRef(@NotBlank String workId, @NotBlank String versionId) { }
    public record OriginResult(@NotBlank String taskId, @NotBlank String resultId, int resultVersion, @NotBlank String manifestHash) { }
    public record ProductReferenceSubmit(@NotBlank String schemaVersion, @NotBlank String operationKey,
            @NotNull DraftRef draftRef, @Valid DraftConfirmation draftConfirmation, @NotNull @Valid ProductRef referenceProduct,
            @Valid OriginResult originResult, @NotNull Spec spec) { }
    public record ProductReferenceUpdate(@NotBlank String action, @Valid ProductRef referenceProduct, @Valid OriginResult originResult) { }
    public record DraftConfirmation(@NotBlank String mode, @NotBlank String confirmedSpecHash) { }
    public record Submit(@NotBlank String schemaVersion, @NotBlank String operationKey,
            @NotBlank String origin, DraftRef draftRef, @NotNull Spec spec, @Valid DraftConfirmation draftConfirmation) {
        public Submit(String schemaVersion, String operationKey, String origin, DraftRef draftRef, Spec spec) {
            this(schemaVersion, operationKey, origin, draftRef, spec, null);
        }
    }
    public record Receipt(String taskId, String operationKey, String action, String decision, String state,
            String rowVersion, String submissionId, String executionId, String resultId,
            String newTaskId, String parentTaskId, String feedbackId, String requestHash,
            String draftId, Integer draftRevision, String draftRowVersion, String reasonCode) {
        public Receipt(String taskId, String operationKey, String action, String decision, String state, String rowVersion,
                String submissionId, String executionId, String resultId, String newTaskId, String parentTaskId,
                String feedbackId, String requestHash) {
            this(taskId, operationKey, action, decision, state, rowVersion, submissionId, executionId, resultId,
                    newTaskId, parentTaskId, feedbackId, requestHash, null, null, null, null);
        }
    }
    public record Page<T>(List<T> rows, long total, int pageNum, int pageSize) { }
    public record TaskPage(List<TaskView> rows, long total, int pageNum, int pageSize) { }
    public record ResultPage(List<ResultView> rows, long total, int pageNum, int pageSize) { }
    public record ActionPage(List<ActionView> rows, long total, int pageNum, int pageSize) { }
    public record TaskView(String taskId, String displayTitle, String origin, String type, String taskType,
            SkillRef skillRef, String state, String rowVersion, int revision, Integer attemptNo,
            String currentSubmissionId, String currentExecutionId, String currentResultId,
            JSONObject specSnapshot, String stageMessage, ResultView currentResult, long createdAt, long updatedAt,
            String parentTaskId, String relationType, QueuedContinuation queuedContinuation, boolean confirmationAvailable,
            NeedsInput needsInput) { }
    public record ResultView(String resultId, int resultVersion, String manifestHash, JSONObject manifest,
            String executionId, long createdAt) { }
    public record Skill(String skillId, String skillVersion, String displayName, String taskType, String schemaVersion,
            String configSchemaVersion, boolean core, List<String> subjects, boolean executionReady,
            List<ExecutionCriteria> executionCriteria, boolean compatibilityReady) {
        public Skill(String skillId, String skillVersion, String displayName, String taskType, String schemaVersion,
                String configSchemaVersion, boolean core, List<String> subjects, boolean executionReady,
                List<ExecutionCriteria> executionCriteria) {
            this(skillId, skillVersion, displayName, taskType, schemaVersion, configSchemaVersion, core, subjects,
                    executionReady, executionCriteria, false);
        }
    }
    public record ProductionOutput(String key, String role, String format, String answerFor) { }
    public record ExecutionCriteria(String subject, java.util.Map<String, Object> parametersMatch,
            boolean requiresEmptyTemplate, List<String> deliverableKeys, List<ProductionOutput> deliverablesMatch) { }
    public record ConfigField(String key, String label, String control, boolean required, Object defaultValue,
            List<String> options, Integer minimum, Integer maximum, Integer maxLength) { }
    public record SkillSchema(Skill skill, List<String> required, List<String> formats, boolean taskTemplateOptional,
            List<ConfigField> fields) { }
    public record ProductionCapability(String mappingId, String mappingVersion, String mappingHash,
            String bundleManifestHash, String toolPolicyHash) { }
    public record Capability(String skillId, String skillVersion, List<String> taskTypes) { }
    public record Claim(String executorId, List<String> acceptedKinds, List<Capability> capabilities,
            String protocolVersion, List<ProductionCapability> productionCapabilities, String referenceResourceProtocolVersion,
            String exactTaskId, String exactSubmissionId) {
        public Claim(String executorId, List<String> acceptedKinds, List<Capability> capabilities, String protocolVersion) {
            this(executorId, acceptedKinds, capabilities, protocolVersion, null, null, null, null);
        }
    }
    public record Lease(@NotBlank String executorId, @NotBlank String epoch, @NotBlank String leaseToken) {
        @Override public String toString() { return "Lease[executorId=" + executorId + ",epoch=" + epoch + ",token=REDACTED]"; }
    }
    public sealed interface WorkPayload permits TaskPayload, DraftPayload { }
    public record TaskPayload(String taskId, String submissionId, String executionId, int attemptNo,
            String inputHash, JSONObject inputEnvelope, String resolvedInputHash,
            JSONObject resolvedInputSnapshot, HistoryRef historyRef, JSONObject continuationContext, List<InputFile> inputFiles,
            List<ReferenceFile> referenceFiles, String ownerId) implements WorkPayload { }
    public record DraftPayload(String draftId, int draftRevision, String requestHash,
            List<JSONObject> messagesSnapshot, String ownerId, JSONObject referenceProduct) implements WorkPayload { }
    public record Assignment(String kind, String assignmentId, Lease lease, long leaseUntil,
            String nextSequence, WorkPayload payload, JSONObject lastCheckpoint) {
        public Assignment(String kind, String assignmentId, Lease lease, long leaseUntil, String nextSequence, WorkPayload payload) {
            this(kind, assignmentId, lease, leaseUntil, nextSequence, payload, null);
        }
    }
    public record LeaseRequest(@NotNull @Valid Lease lease, String inputHash, String resolvedInputHash, Integer draftRevision) { }
    public record Progress(@NotBlank String eventKey, @NotBlank String sequence, @NotNull @Valid Lease lease,
            String inputHash, String resolvedInputHash, String stage, String message,
            JSONObject resolvedInputSnapshot) { }
    public record ResultRequest(@NotBlank String eventKey, @NotBlank String sequence, @NotNull @Valid Lease lease,
            String inputHash, String resolvedInputHash, @NotNull Manifest manifest, @NotBlank String manifestHash) { }
    public record Failure(@NotBlank String eventKey, @NotBlank String sequence, @NotNull @Valid Lease lease,
            String inputHash, String resolvedInputHash, String reasonCode, String message, List<String> evidenceRefs) { }
    public record EventReceipt(String executionId, String eventKey, String decision, String sequence,
            String state, String resultId, Integer resultVersion) { }
    public record EventView(String executionId, String eventKey, String decision, String sequence, String state, String resultId, Integer resultVersion, String payloadHash) { }
    public record AgentCheckpoint(@NotBlank String eventKey, @NotBlank String sequence, @NotNull @Valid Lease lease,
            @NotBlank String inputHash, String resolvedInputHash, @NotBlank String checkpointKind, @NotNull JSONObject summary) { }
    public record InputQuestion(@NotBlank String id, @NotBlank String prompt, List<String> options,
            boolean allowAttachments, List<String> requiredEvidence) { }
    public record InputRequest(@NotBlank String eventKey, @NotBlank String sequence, @NotNull @Valid Lease lease,
            @NotBlank String inputHash, String resolvedInputHash, @NotBlank String requestId,
            @NotNull List<@Valid InputQuestion> questions, List<String> contextRefs, @NotBlank String resumeCheckpointHash) { }
    public record NeedsInput(String requestId, String sourceExecutionId, String requestHash, List<InputQuestion> questions,
            List<String> contextRefs, String resumeCheckpointHash, QueuedContinuation queuedContinuation) { }
    public record QuestionAnswer(@NotBlank String questionId, @NotBlank String answer) { }
    public record QueuedIntentDecision(@NotBlank String mode, @NotBlank String queuedActionId, @NotBlank String requestHash) { }
    public record InputAnswer(@NotBlank String operationKey, @NotBlank String expectedRowVersion, @NotBlank String requestId,
            @NotBlank String sourceExecutionId, @NotBlank String requestHash, @NotNull List<@Valid QuestionAnswer> answers,
            String supplement, List<InputAsset> attachments, @NotNull Spec nextSpec,
            @Valid QueuedIntentDecision queuedIntentDecision) { }
    public record Confirm(@NotBlank String operationKey, @NotBlank String expectedRowVersion,
            @NotBlank String resultId, int resultVersion, @NotBlank String manifestHash) { }
    public record Feedback(@NotBlank String operationKey, @NotBlank String expectedRowVersion,
            @NotBlank String text, String targetResultId) { }
    public record Rework(@NotBlank String operationKey, @NotBlank String expectedRowVersion,
            @NotBlank String basedOnResultId, int resultVersion, @NotBlank String manifestHash,
            @NotNull Spec nextSpec, List<String> feedbackIds, String feedbackText) { }
    public record Continue(@NotBlank String operationKey, @NotBlank String expectedRowVersion,
            String supplement, List<InputAsset> attachments, Spec nextSpec) {
        public Continue(String operationKey, String expectedRowVersion, String supplement, List<InputAsset> attachments) {
            this(operationKey, expectedRowVersion, supplement, attachments, null);
        }
    }
    public record QueuedContinuation(String actionId, String sourceSubmissionId, String supplement,
            List<InputAsset> attachments, int nextRevision, long createdAt, String requestHash) { }
    public record HistoryRef(String taskId, String parentTaskId, String relationType) { }
    public record RoundView(int revision, String submissionId, String inputHash, JSONObject inputEnvelope,
            String executionId, Integer attemptNo, String executionState, ResultView result, long createdAt) { }
    public record WorkspaceThread(String threadKey, String rootTaskId, String activeDraftId, String currentTaskId,
            String title, String taskType, String state, long updatedAt, String diagnostic) { }
    public record WorkspaceThreadPage(List<WorkspaceThread> rows, long total, int pageNum, int pageSize) { }
    public record WorkspaceRoundPage(List<WorkspaceRound> rows, long total, int pageNum, int pageSize) { }
    public record WorkspaceRound(String taskId, String parentTaskId, String relationType, int revision,
            String submissionId, String inputHash, JSONObject inputEnvelope, String executionId,
            Integer attemptNo, String executionState, ResultView result, long createdAt) { }
    public record RoundPage(String taskId, String parentTaskId, String relationType,
            List<RoundView> rows, long total, int pageNum, int pageSize) { }
    public record Withdraw(@NotBlank String operationKey, @NotBlank String expectedRowVersion) { }
    public record Terminate(@NotBlank String operationKey, @NotBlank String expectedRowVersion, @NotBlank String reason) { }
    public record Reassign(@NotBlank String operationKey, @NotBlank String expectedRowVersion,
            String reason, @NotNull Spec spec) { }
    public record ActionView(String actionId, String sequence, String action, String actorKind, String actorId,
            String state, String taskVersion, String submissionId, String executionId, String resultId,
            JSONObject detail, long createdAt) { }
    public record DraftCreate(@NotBlank String operationKey, String message, List<String> assetRefs,
            @Valid ProductRef referenceProduct, @Valid OriginResult originResult) {
        public DraftCreate(String operationKey, String message, List<String> assetRefs) {
            this(operationKey, message, assetRefs, null, null);
        }
    }
    public record DraftMessage(@NotBlank String operationKey, int expectedDraftRevision,
            String message, List<String> assetRefs, String expectedRowVersion, @Valid ProductReferenceUpdate referenceProductUpdate) {
        public DraftMessage(String operationKey, int expectedDraftRevision, String message, List<String> assetRefs) {
            this(operationKey, expectedDraftRevision, message, assetRefs, null, null);
        }
    }
    public record DraftClose(@NotBlank String operationKey, int expectedDraftRevision, String reason) { }
    public record DraftResolution(@NotBlank String eventKey, @NotBlank String sequence, @NotNull @Valid Lease lease,
            int draftRevision, String requestHash, String resolutionKind,
            JSONObject proposal, String question, JSONObject diagnostic) { }
    public record DraftView(String draftId, String state, String rowVersion, int draftRevision,
            List<JSONObject> messages, JSONObject proposal, String proposalHash,
            JSONObject diagnostic, String submittedTaskId, JSONObject recoveredSpec, JSONObject referenceProduct) { }
    public record OutputAsset(String assetId, String contentType, long size, String sha256,
            String fileName, String productId) { }
    public record TemplateRef(String id, String version, String contentHash) { }
    public record TemplateResolution(Object requestedRef, String resolution, TemplateRef template,
            JSONObject probeKeys, String reason) { }
    public record Check(String key, String status, String message) { }
    public record SelfCheck(String status, List<Check> checks, List<String> evidenceAssetIds, String reason) { }
    public record KnowledgeReceipt(List<String> questionIds, List<String> sourceIds, String productWorkId,
            String productVersionId, JSONObject structuredContent) { }
    public record Manifest(String schemaVersion, List<ManifestFile> files, KnowledgeReceipt knowledgeReceipt,
            TemplateResolution templateResolution, SelfCheck selfCheck,
            @JsonIgnore @JSONField(serialize=false) JSONObject raw) {
        @JsonCreator(mode=JsonCreator.Mode.DELEGATING)
        public static Manifest fromJson(JSONObject value) {
            return new Manifest(value.getString("schemaVersion"), value.getList("files", ManifestFile.class),
                    value.getObject("knowledgeReceipt", KnowledgeReceipt.class),
                    value.getObject("templateResolution", TemplateResolution.class),
                    value.getObject("selfCheck", SelfCheck.class), value);
        }
    }
    public record ManifestFile(String fileId, int order, String name, String role, String assetId,
            String productId, String contentType, long size, String sha256, Integer pageCount,
            String answerForFileId) { }
}
