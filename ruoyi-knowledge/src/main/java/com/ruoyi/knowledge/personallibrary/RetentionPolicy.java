package com.ruoyi.knowledge.personallibrary;

import static com.ruoyi.knowledge.personallibrary.LibraryData.JSON;
import static com.ruoyi.knowledge.personallibrary.LibraryData.sha;
import static java.util.stream.Collectors.groupingBy;

import com.ruoyi.knowledge.personallibrary.LibraryModels.Draft;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Edition;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Item;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Slot;
import com.ruoyi.knowledge.personallibrary.PersonalRetention.Hold;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Pure policy shared by the read-only report, the sync path and the expiry worker. */
final class RetentionPolicy {
    private RetentionPolicy() { }
    static final Duration GRACE = Duration.ofDays(30);
    static final String WAIT = "WAIT_DEVICE";
    static final String RECYCLE = "RECYCLE";

    record Decision(Edition edition, Hold hold, String reason, String fingerprint) {
        boolean expired(Instant now) {
            return RECYCLE.equals(reason) && "RECYCLED".equals(edition.retentionState)
                    && edition.recycledAt != null && fingerprint.equals(hold.observation)
                    && !now.isBefore(Instant.parse(edition.recycledAt).plus(GRACE));
        }
    }

    // A later eraser event is not permission to discard the original.
    static String state(Draft draft, String next, boolean hasAssets) {
        if (hasAssets || "EDITED".equals(next)) { return "EDITED"; }
        if ("CLEARED".equals(next)) { return "CLEARED"; }
        if ("EMPTY".equals(next) && blank(draft)) { return "EMPTY"; }
        return "EDITED".equals(draft.contentState) ? "EDITED" : "UNKNOWN";
    }

    private static boolean blank(Draft draft) {
        if (draft.headRevision == null || !draft.headRevision.matches("0|[1-9][0-9]{0,18}")) { return false; }
        return ("0".equals(draft.headRevision) && draft.contentState == null)
                || "EMPTY".equals(draft.contentState) || "CLEARED".equals(draft.contentState);
    }

    private static long rank(Edition edition) {
        String label = edition.versionLabel;
        return label != null && label.matches("[vV][1-9][0-9]{0,9}") ? Long.parseLong(label.substring(1)) : -1;
    }

    private static String protect(Edition e, Item item, Hold hold, List<Draft> drafts,
                                  Set<String> external, Instant now) {
        if (PersonalTrash.manual(e)) { return "MANUAL"; }
        if (item == null || item.trashedAt != null || e.trashedAt != null) { return "TRASH"; }
        if (!"PDF".equals(item.format) || item.sourceWorkId != null || e.workId != null
                || "PRODUCT".equals(item.source)) { return "PUBLIC"; }
        if (hold == null || hold.legacy) { return "LEGACY"; }
        if (rank(e) < 0 || e.files == null || e.files.stream().noneMatch(f ->
                "MAIN".equals(f.slot()) && f.blobId() != null && f.sha256() != null)) { return "UNKNOWN"; }
        for (Draft d : drafts) {
            if (d.conflict) { return "CONFLICT"; }
            if (d.trashedAt != null || !e.itemId.equals(d.itemId)) { return "RECOVERABLE"; }
            if (!blank(d)) { return "EDITED".equals(d.contentState) ? "EDITED" : "UNKNOWN"; }
            if (Objects.equals(item.lastDraftId, d.draftId)) { return "RESUME"; }
        }
        if (external.contains(e.editionId)) { return "REFERENCED"; }
        if (hold.protectedUntil != null && now.isBefore(Instant.parse(hold.protectedUntil))) { return "RESTORED"; }
        if (!hold.devices.isEmpty()) { return WAIT; }
        return null;
    }

    static List<Decision> evaluate(Map<String, Item> items, List<Edition> versions, List<Draft> drafts,
                                   Map<String, Hold> holds, Instant now) {
        var users = drafts.stream().filter(d -> d.editionId != null).collect(groupingBy(d -> d.editionId));
        var external = new HashSet<String>();
        for (var e : versions) {
            if (e.files != null && !PersonalRetention.purged(e)) {
                for (Slot f : e.files) {
                    if (f.editionId() != null && !e.editionId.equals(f.editionId())) {
                        external.add(f.editionId());
                    }
                }
            }
        }
        var blankCounts = new HashMap<String, Integer>();
        var results = new ArrayList<Decision>();
        var ordered = versions.stream().filter(e -> !PersonalRetention.purged(e))
                .sorted(Comparator.comparingLong(RetentionPolicy::rank).reversed()).toList();
        for (Edition e : ordered) {
            Item item = items.get(e.itemId);
            Hold h = holds.get(e.editionId);
            List<Draft> linked = users.getOrDefault(e.editionId, List.of());
            String reason = protect(e, item, h, linked, external, now);
            if (WAIT.equals(reason) && (blankCounts.getOrDefault(e.itemId, 0) < 2
                    || e.editionId.equals(item.latestEditionId))) {
                // Offline work is unknown. Keep the current download and never ask it to relinquish
                // its write lease until two newer, independently confirmed blanks protect the quota.
                reason = "LOCAL";
            }
            if (reason == null) {
                int position = blankCounts.merge(e.itemId, 1, Integer::sum);
                reason = position <= 2 || e.editionId.equals(item.latestEditionId) ? "NEWEST" : RECYCLE;
            }
            String fingerprint = null;
            if (RECYCLE.equals(reason)) {
                fingerprint = sha(JSON.writeValueAsBytes(new Object[] {
                        e.editionId, e.itemId, e.versionLabel, e.answerSetId, e.files, linked
                }));
            }
            results.add(new Decision(e, h, reason, fingerprint));
        }
        return results;
    }

    /** Every private blob is counted at most once, including when two retired versions shared it. */
    static long reclaimable(List<Decision> report, String itemId) {
        var protectedBlobs = new HashSet<String>();
        var candidates = new HashMap<String, Long>();
        for (Decision d : report) {
            if (d.edition.files == null) { continue; }
            for (Slot slot : d.edition.files) {
                if (slot.blobId() == null) { continue; }
                if (itemId.equals(d.edition.itemId) && RECYCLE.equals(d.reason)
                        && slot.size() != null && slot.size().matches("[0-9]{1,18}")) {
                    candidates.put(slot.blobId(), Long.parseLong(slot.size()));
                } else {
                    protectedBlobs.add(slot.blobId());
                }
            }
        }
        candidates.keySet().removeAll(protectedBlobs);
        return candidates.values().stream().reduce(0L, Math::addExact);
    }
}
