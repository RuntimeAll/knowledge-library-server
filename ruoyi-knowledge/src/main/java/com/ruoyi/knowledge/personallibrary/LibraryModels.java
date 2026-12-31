package com.ruoyi.knowledge.personallibrary;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonSetter;
import java.util.List;
import tools.jackson.databind.JsonNode;

/** IDs, versions and lengths are strings even on the JavaScript boundary. */
public final class LibraryModels {
    private LibraryModels() {}

    public record Bootstrap(String deviceId, String clientVersion) {}
    public record BootstrapResult(String spaceId, String seq) {}
    public record SpaceRequest(String spaceId) {}
    public record Changes(String spaceId, String seq, boolean refresh) {}
    public record Usage(String usedBytes, String quotaBytes, String trashBytes) {}
    public record Outline(String outlineId, String title, String subject, String grade, String term,
                          String textbookVersion) {}
    public record Outlines(long total, List<Outline> rows) {}
    public record ShelfNode(String id, String name) {}
    public record ShelfRow(String id, String title, String resourceType, String currentVersionId,
                           int currentVersionNo, List<ShelfNode> path, boolean full, boolean pure,
                           boolean available, String reason, List<String> versionIds, long updatedAt) {}
    public record ShelfFolder(String id, String name, long count) {}
    public record ShelfType(String code, String label, long count) {}
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ShelfPage(List<ShelfRow> rows, long total, int pageNum, int pageSize,
                            List<ShelfNode> path, List<ShelfFolder> folders, List<ShelfFolder> siblings,
                            List<ShelfType> types) {
        public ShelfPage(List<ShelfRow> rows, long total, int pageNum, int pageSize) {
            this(rows, total, pageNum, pageSize, null, null, null, null);
        }
    }
    public record Revision(String draftId, String revision, JsonNode manifest, String previewBlobId) {}
    public record Preview(String spaceId, String previewBlobId) {}
    public record Part(int part, String sha256) {}
    public record Completed(String blobId, String size, String sha256) {}
    public record Snapshot(String spaceId, String snapshotSeq, String seq, String nextPageToken,
                           List<Folder> folders, List<Item> items, List<Edition> editions, List<Draft> drafts) {
        @com.fasterxml.jackson.annotation.JsonProperty("retentionProtocol")
        public int retentionProtocol() { return 1; }
    }

    public abstract static class Write {
        public String spaceId;
        public String opId;
        public String deviceId;
        String presence() { return ""; }
    }
    public static final class Operation extends Write {
        public String action;
        public String folderId;
        public String parentId;
        public String name;
        public String outlineId;
        public String outlineSourceKey;
        public String subject;
        public String grade;
        public String term;
        public String textbookVersion;
        public String itemId;
        public String draftId;
        public String baseRowVersion;
        public Boolean keepContents;
        public String title;
        public Boolean favorite;
        public String typeCode;
        public String lastDraftId;
        boolean folderPresent;
        boolean parentPresent;
        boolean draftPresent;
        @JsonSetter("folderId")
        public void setFolderId(String id) { folderId = id; folderPresent = true; }
        @JsonSetter("parentId")
        public void setParentId(String id) { parentId = id; parentPresent = true; }
        @JsonSetter("lastDraftId")
        public void setLastDraftId(String id) { lastDraftId = id; draftPresent = true; }
        @Override
        String presence() { return folderPresent + "/" + parentPresent + "/" + draftPresent; }
    }
    public static final class Upload extends Write {
        public String purpose;
        public String sha256;
        public String size;
        public String mimeType;
    }
    public static final class NewItem extends Write {
        public String itemId;
        public String title;
        public String folderId;
        public String format;
        public String typeCode;
        public String source;
        public String editionId;
        public String blobId;
    }
    public static final class NewEdition extends Write {
        public String baseEditionId;
        public String editionId;
        public String blobId;
    }
    public abstract static class WithAnswers extends Write {
        public String baseSetId;
        boolean setPresent;
        @JsonSetter("baseSetId")
        public void setBaseSetId(String id) { baseSetId = id; setPresent = true; }
        @Override String presence() { return Boolean.toString(setPresent); }
    }
    public record FileRef(String itemId,String editionId) {}
    public record Answer(String slot,String itemId,String editionId) {}
    public static final class Companion extends WithAnswers {
        public String itemId, slot, blobId, sha256, mainSha256;
    }
    public static final class SetAnswers extends WithAnswers {
        public List<Answer> answers;
    }
    public static final class Copy extends WithAnswers {
        public String sourceItemId;
        public String sourceEditionId;
        public String itemId;
        public String editionId;
        public String title;
        public String source;
        public String folderId;
    }
    public static final class FromProduct extends Write {
        // Leave the v71 idempotency fingerprint unchanged for requests without this field.
        @JsonInclude(JsonInclude.Include.NON_NULL)
        public Boolean followShelf;
        public String workId;
        public String workVersionId;
        public String mainMemberId;
        public String folderId;
        public String typeCode;
    }
    public static final class NewDraft extends Write {
        public String draftId;
        public String itemId;
        public String editionId;
        public String label;
        public Boolean isPrimary;
        public Boolean selectOnCreate;
    }
    // Layout and paper settings are an extensible native editor schema. Store it losslessly.
    public static final class Commit extends Write {
        public String baseRevision;
        public JsonNode manifest;
        public String previewBlobId;
    }
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static final class Receipt {
        static Receipt of(Row row) {
            Receipt r=new Receipt();
            r.rowVersion=row.rowVersion;
            r.updatedAt=row.updatedAt;
            r.trashedAt=row.trashedAt;
            if(row instanceof Folder f){ r.folderId=f.folderId;r.name=f.name;r.parentId=f.parentId; }
            if(row instanceof Item i){ r.itemId=i.itemId;r.folderId=i.folderId;r.title=i.title;
                r.favorite=i.favorite;r.typeCode=i.typeCode;r.editionId=i.latestEditionId; }
            if(row instanceof Draft d){r.draftId=d.draftId;r.headRevision=d.headRevision;r.previewBlobId=d.previewBlobId;}
            if(row instanceof Edition e){
                r.itemId=e.itemId;r.editionId=e.editionId;r.answerSetId=e.answerSetId;
                r.previousEditionId=e.previousEditionId;r.versionLabel=e.versionLabel;
            }
            return r;
        }
        public String opId;
        public String seq;
        public String spaceId;
        public String rowVersion;
        public String folderId;
        public String itemId;
        public String draftId;
        public String editionId;
        public String previousEditionId;
        public String versionLabel;
        public String revision;
        public String headRevision;
        public String previewBlobId;
        public String answerSetId;
        public String name;
        public String title;
        public String parentId;
        public String typeCode;
        public Boolean favorite;
        public String updatedAt;
        public String trashedAt;
        public String deliveryId;
        public String resultId;
        public String status;
        public String uploadId;
        public Integer partSize;
        public List<Integer> receivedParts;
        public String blobId;
    }
    public abstract static class Row {
        public String rowVersion;
        public String updatedAt;
        public String trashedAt;
        String trashGroup;
        abstract String key();
        abstract String kind();
    }
    public static final class Folder extends Row {
        public String folderId;
        public String parentId;
        public String name;
        public String outlineSourceKey;
        @Override String key() { return folderId; }
        @Override String kind() { return "folder"; }
    }
    public static final class Item extends Row {
        public String itemId;
        public String folderId;
        public String title;
        public String format;
        public String typeCode;
        public boolean favorite;
        public String source;
        public String sourceWorkId;
        @JsonInclude(JsonInclude.Include.NON_NULL)
        public String resourceType;
        public FileRef copiedFrom;
        public String latestEditionId;
        public String lastDraftId;
        @Override String key() { return itemId; }
        @Override String kind() { return "item"; }
    }
    public record Slot(String slot, String blobId, String memberId, String sha256, String size, Integer pages,
                       String mimeType, String itemId, String editionId,
                       @JsonInclude(JsonInclude.Include.NON_NULL) String fileName) {
        public Slot(String slot, String blobId, String memberId, String sha256, String size, Integer pages,
                    String mimeType, String itemId, String editionId) {
            this(slot, blobId, memberId, sha256, size, pages, mimeType, itemId, editionId, null);
        }
        Slot as(String role,String item,String edition) {
            return new Slot(role,blobId,memberId,sha256,size,pages,mimeType,item,edition,fileName);
        }
    }
    public static final class AnswerSet extends Row {
        public String answerSetId;
        public String editionId;
        public String previousSetId;
        public List<Slot> files;
        @Override String key() {return answerSetId;}
        @Override String kind() {return "answerSet";}
    }
    public static final class Edition extends Row {
        public String editionId;
        public String itemId;
        public String versionLabel;
        public String previousEditionId;
        public String answerSetId;
        public String workId;
        public String workVersionId;
        @JsonInclude(JsonInclude.Include.NON_NULL) public String retentionState;
        @JsonInclude(JsonInclude.Include.NON_NULL) public String recycledAt;
        @JsonInclude(JsonInclude.Include.NON_NULL) public Boolean needsAck;
        public List<Slot> files;
        @Override String key() { return editionId; }
        @Override String kind() { return "edition"; }
    }
    public static final class Draft extends Row {
        public String draftId;
        public String itemId;
        public String editionId;
        public String label;
        public boolean isPrimary;
        public boolean conflict;
        @JsonInclude(JsonInclude.Include.NON_NULL) public String contentState;
        public String headRevision;
        public String previewBlobId;
        @Override String key() { return draftId; }
        @Override String kind() { return "draft"; }
    }
}
