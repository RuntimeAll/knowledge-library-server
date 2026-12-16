package com.ruoyi.knowledge.productlibrary;

/** Persistence-only typed rows, explicitly mapped with autoMapping disabled. */
public final class ProductLibraryRows {
    private ProductLibraryRows() { }
    public static final class Work {
        public String id, originKey, title, subject, resourceType, state, currentVersionId, createBy, catalogStatus, assetStatus;
        public long mainRootId, rowVersion, createdAt, updatedAt;
        public int currentVersionNo, relatedCount;
        public boolean currentContentAvailable;
        public long mainProductId;
    }
    public record OriginQuery(String workId, String versionId, String owner, long offset, int limit) { }
    public static final class Origin {
        public String taskId, submissionId, executionId, resultId, manifestHash;
        public int revision, resultVersion;
        public Integer attemptNo;
        public long createdAt;
    }
    public static final class Version {
        public String id, workId, operationKey, requestHash, state, note, createBy;
        public int versionNo;
        public long mainProductId, createdAt;
    }
    public static final class Member {
        public String id, versionId, role, answerForId;
        public long productId;
        public Integer pageCount;
        public long assetId, size;
        public String fileName, contentType, sha256, assetStatus, catalogStatus;
    }
    public record CoverSource(long assetId, String contentType, long size, String sha256) { }
    public static final class Relation {
        public String id, workId, relatedWorkId, type, baseVersionId, operationKey, requestHash, note, createBy;
        public long createdAt;
    }
    public static final class Related {
        public String relationId, workId, title, type, baseVersionId, direction;
        public int currentVersionNo;
    }
    public static final class File {
        public long id, rootProductId, assetId, size;
        public int versionNo;
        public Long renderJobId;
        public String title, subject, resourceType, audienceRole, renderOutputKey, fileName, contentType, sha256, assetStatus, createBy, catalogStatus;
        public Integer pageCount;
    }
    public static final class Binding {
        public String workId, state, role;
        public long productId;
    }
    public static final class RenderState {
        public long id;
        public String state, rolesJson;
    }
    public static final class QuestionLink {
        public long productId, questionId;
        public int seq;
        public String stemHash;
    }
}
