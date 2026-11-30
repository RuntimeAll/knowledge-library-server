package com.ruoyi.knowledge.layout;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/** Original versioned inputs retained alongside the common render and archival metadata. */
public record KbRenderV2Snapshot(
        String schemaVersion, String title, String type,
        KbProductV2Preflight.CompositionRef compositionRef,
        KbProductV2Preflight.TemplateRef templateRef,
        Map<String, Object> composition, Map<String, Object> template,
        Map<String, Object> resolvedParameters, List<Slot> slots) {
    public record Slot(String slotId, String nodeId, String questionId, String rowVersion,
                       BigDecimal score, List<PartScore> partScores) {}

    public record PartScore(String partKey, BigDecimal score) {}
}
