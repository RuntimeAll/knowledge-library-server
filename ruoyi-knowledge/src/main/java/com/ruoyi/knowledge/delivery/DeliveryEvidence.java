package com.ruoyi.knowledge.delivery;

import com.alibaba.fastjson2.JSON;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.domain.KbProduct;
import com.ruoyi.knowledge.dto.KbAgentProductRequest;
import com.ruoyi.knowledge.layout.KbSourceTemplateArchive;
import java.util.HashSet;
import java.util.List;
import java.util.regex.Pattern;

/** Per-file external evidence. Its presence never establishes a catalog question reference. */
public record DeliveryEvidence(String schemaVersion, String basis, String scope, Template template,
                               String sourceVisibility, String answerLayout, String fileSha256,
                               String rosterSha256, Integer pageCount, String reviewRef, List<Item> items) {
    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9_.-]{1,64}");
    static final String SCHEMA = "kb-delivery-evidence/v1";
    private static final String ORDINARY = "kb-delivery-evidence/v2";

    boolean ordinary() { return ORDINARY.equals(schemaVersion); }

    public record Template(String experienceId, String templateVersionId, Integer versionNo,
                           String definitionHash, String sourceAssetId, String sourceSha256) {
        @JsonAnySetter
        public void unknown(String name, Object value) { valid(false); }
    }

    public record SourceSlot(String materialId, Integer structureVersion, String slotId) {
        @JsonAnySetter
        public void unknown(String name, Object value) { valid(false); }
    }

    public record Item(Integer seq, String slotKey, String questionId, String questionRowVersion,
                       String contentRevisionId, String contentHash, SourceSlot sourceSlot, Integer sourcePosition,
                       String partKey, List<String> requiresPartKeys, Integer page, Integer answerPage,
                       String clientKey, String bindingStatus) {
        @JsonAnySetter
        public void unknown(String name, Object value) { valid(false); }

        void validate(int expected, int total, boolean ordinary) {
            valid(seq != null && seq == expected && token(slotKey, 128));
            if (ordinary) {
                valid(token(clientKey, 160) && sourceSlot == null && sourcePosition == null
                        && partKey == null && requiresPartKeys == null
                        && (page == null || positive(page) && page <= total)
                        && (answerPage == null || positive(answerPage) && answerPage <= total));
                if ("UNBOUND".equals(bindingStatus)) {
                    valid(questionId == null && questionRowVersion == null
                            && contentRevisionId == null && contentHash == null);
                    return;
                }
                valid("BOUND".equals(bindingStatus));
            } else {
                valid(clientKey == null && bindingStatus == null);
            }
            valid(digest(contentHash));
            id(questionId);
            if (!"0".equals(questionRowVersion)) { id(questionRowVersion); }
            if (contentRevisionId != null) { id(contentRevisionId); }
            if (ordinary) { return; }
            valid(sourceSlot != null && positive(sourceSlot.structureVersion()) && positive(sourcePosition)
                    && token(sourceSlot.slotId(), 128));
            id(sourceSlot.materialId());
            valid(partKey != null && requiresPartKeys != null && requiresPartKeys.size() <= 64);
            if (partKey.isEmpty()) {
                valid(requiresPartKeys.isEmpty());
            } else {
                valid(contentRevisionId != null && KEY.matcher(partKey).matches());
                var seen = new HashSet<>(List.of(partKey));
                for (String key : requiresPartKeys) {
                    valid(key != null && KEY.matcher(key).matches() && seen.add(key));
                }
            }
            valid(positive(page) && positive(answerPage) && page < answerPage && answerPage <= total);
        }
    }

    @JsonAnySetter
    public void unknown(String name, Object value) { valid(false); }

    public static void checkInput(KbAgentProductRequest request) {
        if (request.deliveryEvidence() == null) { return; }
        var raw = request.product();
        valid(request.sourceTemplateArchive() == null && request.expectedMaterialRowVersion() == null
                && request.questionRefs() != null && request.questionRefs().isEmpty()
                && (raw.getQuestionRefs() == null || raw.getQuestionRefs().isEmpty())
                && request.profile() != null && raw.getProfile() == null);
    }

    public void validate(KbProduct data) {
        var profile = data.getProfile();
        valid(profile != null && roleAllowed(profile.getAudienceRole()) && acceptsResource(profile.getResourceType())
                && "DRAFT".equals(profile.getCatalogStatus()) && "UNKNOWN".equals(profile.getProvenanceStatus())
                && data.getQuestionRefs() != null && data.getQuestionRefs().isEmpty()
                && data.getMaterialId() == null && data.getExpectedMaterialRowVersion() == null
                && data.getRenderJobId() == null && data.getRenderOutputKey() == null
                && data.getPrimaryProductId() == null && data.getSnapshotJson() == null
                && data.getAssetId() != null && data.getAssetId() > 0);
        verifyShape();
    }

    boolean acceptsResource(String type) {
        return !ordinary() || type != null && !type.isBlank()
                && !"COURSEWARE".equals(type) && !"DAILY_PRACTICE".equals(type);
    }

    boolean roleAllowed(String role) {
        return "COMBINED".equals(role) || ordinary() && "STUDENT".equals(role);
    }

    void verifyShape() {
        valid("EXTERNAL_ROSTER".equals(basis) && "OWN_USE_DRAFT".equals(scope)
                && digest(fileSha256) && digest(rosterSha256) && positive(pageCount));
        if (reviewRef != null) {
            valid(token(reviewRef, 160) && reviewRef.matches("[\\p{L}\\p{N}_.:-]+") && !reviewRef.contains(".."));
        }
        if (ordinary()) {
            valid(template == null && sourceVisibility == null && answerLayout == null);
        } else {
            valid(SCHEMA.equals(schemaVersion) && reviewRef != null && "RED_APPENDIX".equals(answerLayout)
                    && ("SHOW".equals(sourceVisibility) || "HIDE".equals(sourceVisibility)));
            valid(template != null && digest(template.definitionHash()) && digest(template.sourceSha256())
                    && positive(template.versionNo()));
            id(template.experienceId());
            id(template.templateVersionId());
            id(template.sourceAssetId());
        }
        valid(items != null && !items.isEmpty() && items.size() <= 500);
        var keys = new HashSet<String>();
        int lastExercise = 0;
        int firstAnswer = Integer.MAX_VALUE;
        for (int n = 0; n < items.size(); n++) {
            var item = items.get(n);
            valid(item != null && keys.add(item.slotKey()));
            item.validate(n + 1, pageCount, ordinary());
            if (ordinary()) { continue; }
            lastExercise = Math.max(lastExercise, item.page());
            firstAnswer = Math.min(firstAnswer, item.answerPage());
        }
        valid(lastExercise < firstAnswer);
    }

    public void sameEditionAs(KbProduct previous) {
        var snapshot = JSON.parseObject(previous.getSnapshotJson());
        var prior = snapshot == null ? null : snapshot.getJSONObject("deliveryEvidence");
        if (prior != null) {
            current(schemaVersion.equals(prior.getString("schemaVersion"))
                    && (ordinary() || sourceVisibility.equals(prior.getString("sourceVisibility"))));
        }
    }

    KbSourceTemplateArchive source() {
        var ref = new KbSourceTemplateArchive.TemplateRef(template.experienceId(), template.templateVersionId(),
                template.versionNo(), template.definitionHash());
        return new KbSourceTemplateArchive(ref, template.sourceAssetId(), template.sourceSha256(),
                fileSha256, "COMBINED");
    }

    static boolean positive(Integer value) { return value != null && value > 0; }
    static boolean token(String value, int max) {
        return value != null && !value.isBlank() && value.length() <= max && value.equals(value.strip())
                && value.chars().noneMatch(Character::isISOControl);
    }
    static boolean digest(String value) { return value != null && value.matches("[0-9a-f]{64}"); }
    static long id(String value) {
        valid(value != null && value.matches("[1-9][0-9]{0,18}"));
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException overflow) {
            throw new ServiceException("编号超出有效范围", 400);
        }
    }
    static void valid(boolean condition) {
        if (!condition) { throw new ServiceException("本版文件、题位凭据或参数不符合约定", 400); }
    }
    static void current(boolean condition) {
        if (!condition) { throw new ServiceException("指定文件、题位、版次或摘要不一致，请按原回执核对", 409); }
    }
}
