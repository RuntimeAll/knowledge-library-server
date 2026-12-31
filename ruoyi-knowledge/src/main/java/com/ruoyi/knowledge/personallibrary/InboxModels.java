package com.ruoyi.knowledge.personallibrary;

import com.ruoyi.knowledge.personallibrary.LibraryModels.Receipt;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Row;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Slot;
import com.ruoyi.knowledge.personallibrary.LibraryModels.WithAnswers;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Write;
import java.util.List;

/** Delivery identity and origin live in the owner's space. No caller-selected recipient. */
public final class InboxModels {
    private InboxModels() {}

    public record Part(String blobId, String sha256, String fileName) {}

    public static final class Delivery extends WithAnswers {
        public String workKey, resultId, taskId, channel, channelReceipt, sourceVersion;
        public String suggestedPath, title, typeCode, mode, itemId, editionId, baseEditionId;
        public Part main, answer, analysis;
        public List<Part> attachments;
    }

    public static final class Action extends Write {
        public String action, baseRowVersion, folderId;
    }

    public record Origin(String channel, String taskId, String channelReceipt) {}
    public record Page(String spaceId, List<Entry> rows, long total, int pageNum, int pageSize) {}

    public static final class Entry extends Row {
        public String deliveryId, workKey, resultId, taskId, channel, sourceVersion, suggestedPath;
        public String title, typeCode, mode, itemId, editionId, baseEditionId, baseSetId;
        public String status, folderId, answerSetId;
        public boolean read;
        public List<String> channels;
        public List<Origin> origins;
        public List<Slot> files;

        @Override String key() { return deliveryId; }
        @Override String kind() { return "inbox"; }

        Receipt receipt() {
            var result = Receipt.of(this);
            result.deliveryId = deliveryId;
            result.resultId = resultId;
            result.itemId = itemId;
            result.editionId = editionId;
            result.status = status;
            result.folderId = folderId;
            result.answerSetId = answerSetId;
            return result;
        }
    }
}
