package com.ruoyi.knowledge.delivery;

import com.ruoyi.knowledge.delivery.DeliveryEvidence.SourceSlot;
import java.util.List;

public record DeliveryView(String productId, Integer versionNo, String assetId, String sha256,
                           String fileName, Long size, String workId, String versionId, String memberId,
                           String audienceRole, String catalogStatus, String sourceVisibility, String answerLayout,
                           Template template, String status, List<String> gaps, Integer pageCount,
                           String rosterSha256, String reviewRef, List<Position> items, Download download) {
    public record Template(String experienceId, String templateVersionId, Integer versionNo,
                           String definitionHash, String sourceAssetId, String sourceSha256, String binding) {
        static Template unknown() { return new Template(null, null, null, null, null, null, "UNKNOWN"); }
    }

    public record Position(Integer seq, String slotKey, String questionId, String questionRowVersion,
                           String contentRevisionId, String contentHash, SourceSlot sourceSlot,
                           Integer sourcePosition, String partKey, List<String> requiresPartKeys, Integer page,
                           Integer answerPage, String basis, List<String> gaps,
                           String clientKey, String bindingStatus) {}

    public record Download(String kind) {}
    public record Access(boolean experience, boolean questions, boolean materials, boolean assets, boolean download) {}
}
