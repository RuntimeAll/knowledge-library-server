package com.ruoyi.knowledge.taskcenter;

/** Mapper-owned persistent facts. Existing table identities remain unchanged. */
public final class TaskCenterRows {
    private TaskCenterRows() { }
    public static class Work {
        public String id, ownerUserId, ownerUsername, taskType, displayTitle, state, protocolVersion, lifecycleState;
        public String currentSubmissionId, currentExecutionId, currentResultId, stageMessage, origin, skillId, skillVersion;
        public String parentTaskId, relationType, baseResultId, terminationReason;
        public Integer currentAttempt;
        public int revision;
        public long rowVersion, lastActionSequence, createdAt, updatedAt;
    }
    public static class Submission {
        public String id, workOrderId, ownerUserId, operationKey, requestHash, inputHash, configJson;
        public String templateSnapshotJson, feedbackSnapshotJson, basedOnResultId;
        public Long layoutVersionId;
        public int revision;
        public long createdAt;
    }
    public static class Execution {
        public String id, submissionId, workOrderId, state, executorId, leaseTokenHash, inputHash;
        public String resolvedInputSnapshotJson, resolvedInputHash, resolutionJson;
        public int attemptNo;
        public long epoch, leaseUntil, lastSequence, createdAt, updatedAt;
    }
    public static class Result {
        public String id, workOrderId, submissionId, executionId, summaryJson, knowledgeReceiptJson;
        public String manifestVersion, manifestJson, manifestHash, productWorkId, productVersionId;
        public int resultVersion;
        public long createdAt;
    }
    public static class FileRow {
        public String id, resultSetId, sheetId, role, fileName, contentType, sha256, answerForFileId;
        public int seq, copyIndex;
        public Long productId;
        public long assetId, fileSize;
        public Integer pageCount;
    }
    public static class Action {
        public String id, workOrderId, actionType, actorKind, actorId, operationKey, requestHash, requestJson, responseJson;
        public String fromState, toState, submissionId, executionId, resultSetId;
        public long sequence, taskVersion, createdAt;
    }
    public static class Event {
        public String id, executionId, eventKey, payloadHash, payloadJson, decision, resultId;
        public long epoch, sequence, receivedAt;
    }
    public static class Draft {
        public String id, ownerUserId, state, createOperationKey, createRequestHash, createReceiptJson;
        public String messagesJson, requestKey, requestHash, proposalJson, proposalHash, diagnosticJson;
        public String executorId, leaseTokenHash, submittedTaskId;
        public int draftRevision;
        public long rowVersion, epoch, leaseUntil, lastSequence, createdAt, updatedAt;
    }
    public static class Asset {
        public long assetId, fileSize;
        public String status, createBy, originalName, contentType, sha256, externalKey, purpose;
    }
    public static class Product { public long id, assetId; public String createBy; }
    public static class WorkspaceRow {
        public String threadKey, rootTaskId, activeDraftId, currentTaskId, title, taskType, state, diagnostic;
        public long updatedAt;
    }
    public static class Round {
        public String id, workOrderId, configJson, feedbackSnapshotJson, basedOnResultId, inputHash;
        public String executionId, executionState, resultId, manifestJson, manifestHash;
        public int revision;
        public Integer attemptNo, resultVersion, basisResultVersion;
        public String basisManifestHash, parentTaskId, relationType;
        public long createdAt, resultCreatedAt;
    }
    public record WorkspaceQuery(String owner, String root, String keyword, String state, long offset, int limit) { }
    public record Query(String owner, String state, String skillId, String origin, String keyword, long offset, int limit) { }
}
