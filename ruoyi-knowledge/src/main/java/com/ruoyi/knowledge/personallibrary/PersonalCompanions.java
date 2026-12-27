package com.ruoyi.knowledge.personallibrary;

import com.ruoyi.knowledge.personallibrary.LibraryModels.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.stream.Collectors;

/** Compatibility for pre-R4 automatic companions. Projection only, never delete the originals. */
final class PersonalCompanions {
    private PersonalCompanions() {}
    static boolean generated(String space, Edition parent, Slot child) {
        if (!("ANSWER_ONLY".equals(child.slot()) || "ANSWER_INLINE".equals(child.slot()))) {return false;}
        String key=String.join("\0","answer-document",space,parent.itemId,child.slot());
        return ("cx-"+LibraryData.sha(key.getBytes(StandardCharsets.UTF_8))).equals(child.itemId());
    }
    static Snapshot project(LibraryTransaction t, Snapshot s) {
        // The older delivery script created deterministic cx-<64 hex> child IDs.
        // Read the historical pairing only for spaces containing such candidates.
        if (s.items().stream().noneMatch(i->"CODEX".equals(i.source) && i.itemId.matches("cx-[a-f0-9]{64}"))) {
            return s;
        }
        return project(s,t.db.rows(t.space,"answerSet",AnswerSet.class));
    }

    static Snapshot project(Snapshot s, List<AnswerSet> prior) {
        var children=new HashSet<String>();
        var parents=new HashMap<String,String>();
        var byId=s.items().stream().collect(Collectors.toMap(i->i.itemId,i->i));
        var versions=s.editions().stream().collect(Collectors.groupingBy(e->e.itemId));
        var used=new HashSet<String>();
        var observed=new HashSet<String>();
        for(var d:s.drafts()) {used.add(d.itemId);}
        for(var i:s.items()) {if(i.copiedFrom!=null){used.add(i.copiedFrom.itemId());}}
        var bindings=new ArrayList<>(s.editions());
        // A first R4 repair replaces the old pointer. Keep an untouched legacy companion
        // folded by its previous verified binding instead of exposing an orphan on refresh.
        var byEdition=s.editions().stream().collect(Collectors.toMap(e->e.editionId,e->e));
        for(var set:prior){
            var owner=byEdition.get(set.editionId);
            if(owner==null || set.files==null || set.answerSetId.equals(owner.answerSetId)) {continue;}
            var archive=new Edition();archive.itemId=owner.itemId;
            archive.files=set.files.stream().filter(f->generated(s.spaceId(),owner,f)).toList();
            if(!archive.files.isEmpty()){bindings.add(archive);}
        }
        for(var e:bindings){
            Item owner=byId.get(e.itemId);
            for(var f:e.files) {
                if(f.itemId()==null || e.itemId.equals(f.itemId())) {continue;}
                if(owner==null || owner.trashedAt!=null || !"CODEX".equals(owner.source) || !generated(s.spaceId(),e,f)){
                    used.add(f.itemId());continue;
                }
                var matches=versions.getOrDefault(f.itemId(),List.of()).stream().filter(v->v.editionId.equals(f.editionId())
                    && v.trashedAt==null && v.files.size()==1 && "MAIN".equals(v.files.get(0).slot())
                    && f.blobId()!=null && f.blobId().equals(v.files.get(0).blobId())
                    && f.sha256()!=null && f.sha256().equals(v.files.get(0).sha256())).count();
                if(matches!=1){used.add(f.itemId());continue;}
                observed.add(f.editionId());
                parents.put(f.itemId(),owner.itemId);
            }
        }
        for(var key:parents.keySet()) {
            var item=byId.get(key);
            var owner=byId.get(parents.get(key));
            var rows=versions.get(key);
            if(item==null || used.contains(key) || item.trashedAt!=null || item.favorite || item.lastDraftId!=null
                || item.copiedFrom!=null || item.sourceWorkId!=null || !"CODEX".equals(item.source)
                || !"PDF".equals(item.format) || !"其他".equals(item.typeCode)
                || !Objects.equals(item.folderId,owner.folderId) || !Integer.toString(rows.size()).equals(item.rowVersion)
                || !rows.stream().allMatch(v->observed.contains(v.editionId))) {continue;}
            children.add(key);
        }
        if(children.isEmpty()){return s;}
        List<Edition> projected=new ArrayList<>();
        for(var e:s.editions()) {
            if(children.contains(e.itemId)){continue;}
            if(e.files.stream().noneMatch(f->children.contains(f.itemId()))) {projected.add(e);continue;}
            var copy=LibraryData.read(LibraryData.payload(e),Edition.class);
            copy.files=e.files.stream().map(f->children.contains(f.itemId())?f.as(f.slot(),e.itemId,e.editionId):f).toList();
            projected.add(copy);
        }
        return new Snapshot(s.spaceId(),s.snapshotSeq(),s.seq(),s.nextPageToken(),s.folders(),
            s.items().stream().filter(i->!children.contains(i.itemId)).toList(),projected,s.drafts());
    }
}
