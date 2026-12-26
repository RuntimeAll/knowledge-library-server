package com.ruoyi.knowledge.delivery;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONException;
import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.catalog.KbProductQuestionRef;
import com.ruoyi.knowledge.delivery.DeliveryEvidence.SourceSlot;
import com.ruoyi.knowledge.delivery.DeliveryView.Position;
import com.ruoyi.knowledge.domain.KbProduct;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import static com.ruoyi.knowledge.delivery.DeliveryEvidence.current;
import static com.ruoyi.knowledge.delivery.DeliveryEvidence.digest;

/** Read immutable per-file facts. Never replace missing slots or page numbers with live question data. */
final class DeliveryProofs {
    private DeliveryProofs() {}

    static JSONObject snapshot(KbProduct file, Set<String> gaps) {
        try {
            var stored = JSON.parseObject(file.getSnapshotJson());
            return stored == null ? new JSONObject() : stored;
        } catch (JSONException invalid) {
            gaps.add("SNAPSHOT_INVALID");
            return new JSONObject();
        }
    }

    static DeliveryEvidence external(JSONObject snapshot, String sha, Set<String> gaps) {
        if (!snapshot.containsKey("deliveryEvidence")) { return null; }
        DeliveryEvidence proof;
        try {
            proof = snapshot.getObject("deliveryEvidence", DeliveryEvidence.class);
            if (proof == null) { gaps.add("EVIDENCE_INVALID"); return null; }
            proof.verifyShape();
        } catch (ServiceException | JSONException | IllegalArgumentException invalid) {
            gaps.add("EVIDENCE_INVALID");
            return null;
        }
        current(sha == null || proof.fileSha256().equals(sha));
        return proof;
    }

    static List<Position> positions(KbProduct file, JSONObject snapshot, DeliveryEvidence evidence,
                                    boolean materials, Set<String> gaps) {
        if (!materials) { gaps.add("MATERIAL_FORBIDDEN"); }
        var refs = frozen(file, snapshot, gaps);
        if (!refs.isEmpty()) {
            List<Position> positions = new ArrayList<>();
            for (var ref : refs) {
                var row = formal(ref, snapshot.getJSONObject("v2Archive"), materials);
                positions.add(row);
                gaps.addAll(row.gaps());
            }
            if (evidence != null) { gaps.add("SEPARATE_EXTERNAL_ROSTER"); }
            return List.copyOf(positions);
        }
        if (evidence == null) {
            gaps.add("ROSTER_MISSING");
            return List.of();
        }
        gaps.add("OFFICIAL_ROSTER_NOT_FROZEN");
        return evidence.items().stream().map(r -> {
            var missing = new ArrayList<String>();
            if ("UNBOUND".equals(r.bindingStatus())) {
                missing.add("QUESTION_UNBOUND");
            } else if (r.contentRevisionId() == null) {
                missing.add("REVISION_MISSING");
            }
            if (r.page() == null || r.answerPage() == null) { missing.add("PAGES_MISSING"); }
            if (materials && r.sourceSlot() == null) { missing.add("SOURCE_SLOT_MISSING"); }
            gaps.addAll(missing);
            return new Position(r.seq(), r.slotKey(), r.questionId(), r.questionRowVersion(),
                    r.contentRevisionId(), r.contentHash(), materials ? r.sourceSlot() : null,
                    materials ? r.sourcePosition() : null, r.partKey(), r.requiresPartKeys(), r.page(),
                    r.answerPage(), "EXTERNAL_ROSTER", List.copyOf(missing), r.clientKey(), r.bindingStatus());
        }).toList();
    }

    private static List<KbProductQuestionRef> frozen(KbProduct file, JSONObject snapshot, Set<String> gaps) {
        List<KbProductQuestionRef> rows = file.getQuestionRefs();
        var refs = snapshot.getJSONArray("questionRefs");
        if (refs != null && !refs.isEmpty()) {
            try {
                rows = refs.toJavaList(KbProductQuestionRef.class);
            } catch (JSONException invalid) {
                gaps.add("SNAPSHOT_INVALID");
                return List.of();
            }
        }
        if (rows == null) { return List.of(); }
        return rows.stream().filter(Objects::nonNull)
                .sorted(Comparator.comparing(KbProductQuestionRef::getSeq, Comparator.nullsLast(Integer::compare)))
                .toList();
    }

    private static Position formal(KbProductQuestionRef ref, JSONObject nativeArchive, boolean materials) {
        var locator = locator(ref.getItemLocator());
        var missing = new ArrayList<String>();
        String row = Objects.toString(ref.getQuestionRowVersion(), null);
        String question = Objects.toString(ref.getQuestionId(), null);
        var source = materials ? slot(locator.getJSONObject("sourceSlot")) : null;
        Integer position = materials ? positive(locator, "sourcePosition") : null;
        var sequence = ref.getSeq();
        String key = locator.getString("slotKey");
        if (materials && nativeArchive != null && sequence != null && sequence > 0) {
            var slots = nativeArchive.getJSONArray("slots");
            var composition = nativeArchive.getJSONObject("compositionRef");
            if (slots != null && slots.size() >= sequence && composition != null) {
                var selected = slots.getJSONObject(sequence - 1);
                if (selected != null && question != null && question.equals(selected.getString("questionId"))
                        && row != null && row.equals(selected.getString("rowVersion"))) {
                    key = selected.getString("slotId");
                    source = new SourceSlot(composition.getString("compositionId"),
                            positive(composition, "structureVersion"), key);
                    position = sequence;
                } else { missing.add("SOURCE_SLOT_CONFLICT"); }
            }
        }
        var page = positive(locator, "page");
        var answer = positive(locator, "answerPage");
        if (page == null || answer == null) { missing.add("PAGES_MISSING"); }
        if (materials && (source == null || position == null)) { missing.add("SOURCE_SLOT_MISSING"); }
        var revision = locator.getString("contentRevisionId");
        if (revision == null) { missing.add("REVISION_MISSING"); }
        String hash = locator.getString("contentHash");
        if (!digest(hash)) { hash = null; missing.add("CONTENT_HASH_MISSING"); }
        var prerequisites = locator.getJSONArray("requiresPartKeys");
        return new Position(sequence, key, question, row, revision, hash, source, position,
                locator.getString("partKey"), prerequisites == null ? List.of() : prerequisites.toJavaList(String.class),
                page, answer, "FROZEN", List.copyOf(missing), null, null);
    }

    private static JSONObject locator(String value) {
        if (value == null || !value.stripLeading().startsWith("{")) { return new JSONObject(); }
        try {
            return JSON.parseObject(value);
        } catch (JSONException invalid) {
            return new JSONObject();
        }
    }

    private static Integer positive(JSONObject object, String key) {
        String raw = object.getString(key);
        return raw != null && raw.matches("[1-9][0-9]{0,8}") ? Integer.valueOf(raw) : null;
    }

    private static SourceSlot slot(JSONObject source) {
        if (source == null) { return null; }
        String material = source.getString("materialId");
        Integer version = positive(source, "structureVersion");
        String slotId = source.getString("slotId");
        return material == null || version == null || slotId == null ? null : new SourceSlot(material, version, slotId);
    }
}
