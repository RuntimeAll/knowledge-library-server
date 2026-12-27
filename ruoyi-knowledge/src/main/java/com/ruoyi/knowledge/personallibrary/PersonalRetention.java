package com.ruoyi.knowledge.personallibrary;

import static com.ruoyi.knowledge.personallibrary.LibraryData.check;
import static com.ruoyi.knowledge.personallibrary.LibraryData.id;
import static com.ruoyi.knowledge.personallibrary.LibraryData.number;
import static com.ruoyi.knowledge.personallibrary.RetentionPolicy.RECYCLE;
import static com.ruoyi.knowledge.personallibrary.RetentionPolicy.WAIT;
import static java.util.stream.Collectors.toMap;

import com.ruoyi.knowledge.personallibrary.LibraryModels.Copy;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Edition;
import com.ruoyi.knowledge.personallibrary.LibraryModels.NewDraft;
import com.ruoyi.knowledge.personallibrary.LibraryModels.NewEdition;
import com.ruoyi.knowledge.personallibrary.LibraryModels.NewItem;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Receipt;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Row;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Write;
import com.ruoyi.knowledge.personallibrary.RetentionPolicy.Decision;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** All mutations run inside the same owner-locked transaction as the related library operation. */
public final class PersonalRetention {
    private PersonalRetention() { }
    public static final class Request extends Write {
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        public String baseSeq;
        public String action;
        public String editionId;
        public String baseRowVersion;
    }
    public record Version(String editionId, String versionLabel, String reason, int pendingDevices,
                          String recycledAt, String expiresAt) { }
    public record Report(String itemId, String seq, String potentialBytes, List<Version> versions) { }

    /** Private records, never serialized to the client. Missing record means pre-R4 or public. */
    static final class Hold extends Row {
        public String editionId;
        public Set<String> devices = new HashSet<>();
        public boolean legacy;
        public String observation;
        public String protectedUntil;
        public Hold() { }
        Hold(String editionId) { this.editionId = editionId; }
        @Override String kind() { return "retention"; }
        @Override String key() { return editionId; }
    }
    static boolean purged(Edition e) { return "PURGED".equals(e.retentionState); }
    private static Map<String, Hold> holds(LibraryTransaction t) {
        return t.db.rows(t.space, "retention", Hold.class).stream().collect(toMap(Hold::key, h -> h));
    }
    static void decorate(LibraryTransaction t, List<Edition> versions, String device) {
        if (device == null || versions.stream().noneMatch(e -> "CANDIDATE".equals(e.retentionState))) { return; }
        id(device);
        var leases = holds(t);
        for (var e : versions) {
            var hold = leases.get(e.editionId);
            if ("CANDIDATE".equals(e.retentionState) && hold != null) { e.needsAck = hold.devices.contains(device); }
        }
    }
    static List<Decision> decisions(LibraryTransaction t, Instant now) {
        var items = t.items().stream().collect(toMap(i -> i.itemId, i -> i));
        return RetentionPolicy.evaluate(items, t.editions(), t.drafts(), holds(t), now);
    }
    static Report report(LibraryTransaction t, String item) {
        t.item(id(item));
        var all = decisions(t, Instant.now());
        var rows = all.stream().filter(d -> item.equals(d.edition().itemId)).map(d -> {
            var e = d.edition();
            String expiry = PersonalTrash.manual(e) || e.recycledAt == null ? null : Instant.parse(e.recycledAt).plus(RetentionPolicy.GRACE).toString();
            return new Version(e.editionId, e.versionLabel, d.reason(),
                    d.hold() == null ? 0 : d.hold().devices.size(), e.recycledAt, expiry);
        }).toList();
        return new Report(item, "" + t.seq, "" + RetentionPolicy.reclaimable(all, item), rows);
    }

    static void reconcile(LibraryTransaction t, Instant now) {
        for (Decision decision : decisions(t, now)) { apply(t, decision, now); }
    }

    static void apply(LibraryTransaction t, Decision d, Instant now) {
        var e = d.edition();
        var hold = d.hold();
        if (hold == null || PersonalTrash.manual(e)) { return; }
        String target = switch (d.reason()) {
            case WAIT -> "CANDIDATE";
            case RECYCLE -> "RECYCLED";
            default -> null;
        };
        if (Objects.equals(e.retentionState, target) && Objects.equals(hold.observation, d.fingerprint())) { return; }
        // Re-entering the newest two is ordinary ranking, not a teacher's restore. Otherwise
        // every older blank eventually gets a temporary exclusion and churns back into the list.
        if ("RECYCLED".equals(e.retentionState)
                && ("EDITED".equals(d.reason()) || "CONFLICT".equals(d.reason()))) {
            hold.protectedUntil = now.plus(RetentionPolicy.GRACE).toString();
        }
        hold.observation = d.fingerprint();
        e.retentionState = target;
        e.recycledAt = RECYCLE.equals(d.reason()) ? now.toString() : null;
        t.save(hold);
        t.save(e);
    }

    private static void claim(LibraryTransaction t, Map<String, Hold> holds, String editionId, String device, Instant now, boolean renew) {
        var hold = holds.get(editionId);
        if (hold == null) { return; }
        boolean changed = device == null ? !hold.legacy : hold.devices.add(id(device));
        if (device == null) { hold.legacy = true; }
        if (hold.observation != null) {
            hold.protectedUntil = now.plus(RetentionPolicy.GRACE).toString();
            changed = true;
        }
        if (changed || renew) {
            // Even a repeat download by the same device invalidates an in-flight ACK.
            var e = t.edition(editionId);
            if ("CANDIDATE".equals(e.retentionState)) { t.save(e); }
            if (changed) { t.save(hold); }
        }
    }

    static void downloaded(LibraryTransaction t, String edition, String blob, String device) {
        Instant now = Instant.now();
        long seq = t.seq;
        var leases = holds(t);
        if (edition != null) {
            claim(t, leases, edition, device, now, true);
        } else {
            for (var e : t.editions()) {
                if (!purged(e) && !PersonalTrash.manual(e) && e.files.stream().anyMatch(f -> "MAIN".equals(f.slot()) && blob.equals(f.blobId()))) {
                    claim(t, leases, e.editionId, device, now, true);
                }
            }
        }
        if (t.seq != seq) { reconcile(t, now); t.db.publish(t); }
    }

    static void afterWrite(LibraryTransaction t, Write request, String target) {
        Instant now = Instant.now();
        String edit = null;
        if (request instanceof NewItem item && "IPAD".equals(item.source)) { edit = item.editionId; }
        if (request instanceof NewEdition edition) { edit = edition.editionId; }
        if (request instanceof Copy copy && "IPAD".equals(copy.source)) { edit = copy.editionId; }
        if (request instanceof NewDraft draft) { edit = draft.editionId; }
        if (request instanceof LibraryModels.Commit) { edit = t.draft(target).editionId; }
        if (edit != null) { claim(t, holds(t), edit, request.deviceId, now, false); }
        reconcile(t, now);
    }

    static Receipt process(LibraryTransaction t, Request request) {
        if ("EMPTY_TRASH".equals(request.action)) { return PersonalTrash.empty(t, request); }
        var e = "RESTORE".equals(request.action)
                ? t.db.row(t.space,"edition",id(request.editionId),Edition.class,true)
                : t.edition(id(request.editionId));
        t.item(e.itemId);
        check(number(request.baseRowVersion) == number(e.rowVersion), "版次状态已变化，请刷新", 409);
        if ("TRASH".equals(request.action)) { return PersonalTrash.recycle(t, request, e); }
        var h = holds(t).get(e.editionId);
        if ("RESTORE".equals(request.action) && PersonalTrash.manual(e)) {
            return PersonalTrash.restore(t, e, h);
        }
        check(h != null, "旧版或公共版本暂不清理", 409);
        Instant now = Instant.now();
        String action = LibraryData.oneOf(request.action, "ACK", "RESTORE", "CLAIM");
        if ("ACK".equals(action)) {
            check("CANDIDATE".equals(e.retentionState) && h.devices.remove(id(request.deviceId)),
                    "此设备没有待撤销的离线写入权", 409);
        } else {
            if ("RESTORE".equals(action)) {
                check("RECYCLED".equals(e.retentionState), "版次未回收", 409);
            } else { h.devices.add(id(request.deviceId)); }
            h.protectedUntil = now.plus(RetentionPolicy.GRACE).toString();
        }
        t.save(h);
        t.save(e);
        reconcile(t, now);
        return Receipt.of(t.edition(e.editionId));
    }
}
