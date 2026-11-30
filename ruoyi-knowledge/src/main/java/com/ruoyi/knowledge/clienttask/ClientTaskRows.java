package com.ruoyi.knowledge.clienttask;

/** Typed persistence rows. No generic DB facade or raw SQL belongs in services. */
public final class ClientTaskRows {
    private ClientTaskRows() { }
    public static class Work {
        public String id, ownerUserId, ownerUsername, taskType, displayTitle, state;
        public String currentSubmissionId, currentExecutionId, stageMessage;
        public int revision;
        public long rowVersion, createdAt, updatedAt;
    }
    public static class Submission {
        public String id, workOrderId, ownerUserId, operationKey, requestHash, inputHash, configJson;
        public String templateSnapshotJson;
        public Long layoutVersionId;
        public int revision;
        public long createdAt;
    }
    public static class Execution {
        public String id, submissionId, workOrderId, state, executorId, leaseTokenHash;
        public long epoch, leaseUntil, lastSequence, createdAt, updatedAt;
    }
    public static class EventRow {
        public String id, executionId, eventKey, payloadHash, payloadJson, decision, resultId;
        public long epoch, sequence, receivedAt;
    }
    public static class Result {
        public String id, workOrderId, submissionId, executionId, summaryJson, knowledgeReceiptJson;
        public int resultVersion;
        public long createdAt;
    }
    public static class FileRow {
        public String id, resultSetId, sheetId, role, fileName, contentType, sha256;
        public int copyIndex;
        public Integer pageCount;
        public long productId, assetId, fileSize;
    }
    public static class Asset {
        public long assetId, fileSize;
        public String status, createBy, originalName, contentType, sha256;
    }
    public static class Product {
        public long id, assetId;
        public int versionNo;
        public String createBy, audienceRole;
    }
    public static class ProductQuestion { public long productId, questionId; }
    public static class KnowledgeRef {
        public long id;
        public String createBy, subject;
    }
}
