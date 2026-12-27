package com.ruoyi.knowledge.personallibrary;

import static com.ruoyi.knowledge.personallibrary.LibraryData.check;
import static com.ruoyi.knowledge.personallibrary.LibraryData.number;

import com.ruoyi.knowledge.personallibrary.LibraryModels.AnswerSet;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Edition;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Receipt;
import com.ruoyi.knowledge.personallibrary.PersonalRetention.Hold;
import com.ruoyi.knowledge.personallibrary.PersonalRetention.Request;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Explicit user actions. All reads and writes share the owner's transaction and operation receipt. */
final class PersonalTrash {
    private PersonalTrash() { }

    static boolean manual(Edition e) {
        return e.trashGroup != null && "RECYCLED".equals(e.retentionState);
    }

    private static void current(LibraryTransaction t, Request r) {
        check(number(r.baseSeq)==t.seq,"资料清单已更新，请重新确认要删除的内容",409);
    }

    // Public answer links need the source record for permission checks. A private slot instead
    // owns a reference to its immutable bytes, so the source entry can be discarded independently.
    private static void checkLinks(List<Edition> versions, Set<String> removing) {
        for (var e : versions) {
            if (removing.contains(e.editionId) || PersonalRetention.purged(e)) { continue; }
            for (var slot : e.files) {
                check(slot.blobId()!=null || slot.editionId()==null || !removing.contains(slot.editionId()),
                        "其他资料仍在引用此版的书架文件，请先解除关联",409);
            }
        }
    }

    static Receipt recycle(LibraryTransaction t, Request r, Edition e) {
        current(t,r);
        var item=t.item(e.itemId);
        var versions=t.editions();
        check(!"RECYCLED".equals(e.retentionState) && !e.editionId.equals(item.latestEditionId)
                && versions.stream().anyMatch(v->v.itemId.equals(e.itemId) && v.editionId.equals(item.latestEditionId)
                    && !PersonalRetention.purged(v) && !"RECYCLED".equals(v.retentionState) && v.trashedAt==null),
                "当前版或最后一个可用版本不能删除",409);
        checkLinks(versions,Set.of(e.editionId));
        e.trashGroup=LibraryData.uuid();
        e.recycledAt=Instant.now().toString();
        e.retentionState="RECYCLED";
        for (var d : t.drafts()) {
            if (!e.editionId.equals(d.editionId)) { continue; }
            check(e.itemId.equals(d.itemId),"手稿所属资料不一致",409);
            if (d.trashedAt==null) {
                d.trashedAt=e.recycledAt;
                d.trashGroup=e.trashGroup;
                t.save(d);
            }
            if (d.draftId.equals(item.lastDraftId)) { item.lastDraftId=null; t.save(item); }
        }
        t.save(e);
        return Receipt.of(e);
    }

    static Receipt restore(LibraryTransaction t, Edition e, Hold hold) {
        for (var d : t.drafts()) {
            if (e.editionId.equals(d.editionId) && e.trashGroup.equals(d.trashGroup)) {
                d.trashGroup=null; d.trashedAt=null; t.save(d);
            }
        }
        if (hold!=null) {
            hold.protectedUntil=Instant.now().plus(RetentionPolicy.GRACE).toString();
            hold.observation=null;
            t.save(hold);
        }
        e.trashGroup=null; e.recycledAt=null; e.retentionState=null;
        t.save(e);
        return Receipt.of(e);
    }

    static Receipt empty(LibraryTransaction t, Request r) {
        current(t,r);
        check(r.editionId==null && r.baseRowVersion==null,"清空回收站不接受指定版次",400);
        var folders=t.folders();
        var items=t.items();
        var versions=t.editions();
        var removedItems=new HashSet<String>();
        var removedVersions=new HashSet<String>();
        for (var item : items) { if (item.trashedAt!=null) { removedItems.add(item.itemId); } }
        for (var e : versions) {
            if (removedItems.contains(e.itemId) || "RECYCLED".equals(e.retentionState)) {
                removedVersions.add(e.editionId);
            }
        }
        checkLinks(versions,removedVersions);
        var removedDrafts=new HashSet<String>();
        for (var d : t.drafts()) {
            if (d.trashedAt!=null || removedItems.contains(d.itemId) || removedVersions.contains(d.editionId)) {
                removedDrafts.add(d.draftId);
                t.db.retire(t.space,d,++t.seq);
            }
        }
        if (!removedVersions.isEmpty()) {
            for (var a : t.db.rows(t.space,"answerSet",AnswerSet.class)) {
                if (removedVersions.contains(a.editionId)) { t.db.retire(t.space,a,++t.seq); }
            }
            for (var e : versions) {
                if (!removedVersions.contains(e.editionId)) { continue; }
                t.db.detach(t.space,e.kind(),e.editionId);
                // Retain the immutable shelf-version identity to prevent re-import on refresh.
                e.retentionState="PURGED"; e.files=List.of(); e.answerSetId=null; e.trashGroup=null;
                t.save(e);
            }
        }
        for (var i : items) {
            if (removedItems.contains(i.itemId)) { t.db.retire(t.space,i,++t.seq); }
            else {
                check(!removedVersions.contains(i.latestEditionId),"不能清除当前版本",409);
                if (removedDrafts.contains(i.lastDraftId)) { i.lastDraftId=null; t.save(i); }
            }
        }
        for (var f : folders) { if (f.trashedAt!=null) { t.db.retire(t.space,f,++t.seq); } }
        return new Receipt();
    }
}
