package com.ruoyi.knowledge.personallibrary;

import static com.ruoyi.knowledge.personallibrary.LibraryData.check;
import static com.ruoyi.knowledge.personallibrary.LibraryData.id;
import static com.ruoyi.knowledge.personallibrary.LibraryData.number;
import static com.ruoyi.knowledge.personallibrary.LibraryData.text;
import static com.ruoyi.knowledge.personallibrary.LibraryData.type;
import static com.ruoyi.knowledge.personallibrary.LibraryData.uuid;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Draft;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Edition;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Folder;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Item;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Operation;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Receipt;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Row;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Snapshot;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** This instance never outlives its owner-scoped transaction. */
final class LibraryTransaction {
    final PersonalLibraryRepository db;
    final String space;
    final Long quota;
    long seq;
    LibraryTransaction(PersonalLibraryRepository db,String space,long seq,Long quota) {
        this.db=db;this.space=space;this.seq=seq;this.quota=quota;
    }
    Folder folder(String key) {return db.row(space,"folder",key,Folder.class,true);}
    Item item(String key) {return db.row(space,"item",key,Item.class,true);}
    Edition edition(String key) {
        Edition e=db.row(space,"edition",key,Edition.class,true);
        check(!PersonalRetention.purged(e),"原版已释放，请保留本机稿并按原版摘要找回底稿",410);
        check(!PersonalTrash.manual(e),"请先恢复已删除的版本",409);
        return e;
    }
    Draft draft(String key) {return db.row(space,"draft",key,Draft.class,true);}
    List<Item> items(){return db.rows(space,"item",Item.class);}
    List<Edition> editions(){return db.rows(space,"edition",Edition.class);}
    List<Folder> folders(){return db.rows(space,"folder",Folder.class);}
    List<Draft> drafts(){return db.rows(space,"draft",Draft.class);}
    void checkFolder(String key){if(key!=null) { folder(key); }}
    void save(Row row){
        id(row.key());
        long version=row.rowVersion==null?0:number(row.rowVersion);
        row.updatedAt=Instant.now().toString();
        row.rowVersion=Long.toString(version+1);
        db.save(space,row,version,++seq);
        if (version==0 && row instanceof Edition e && e.workId==null) {
            save(new PersonalRetention.Hold(e.editionId));
        }
    }
    Snapshot snapshot(boolean trash) { return snapshot(trash,null); }
    Snapshot snapshot(boolean trash,String deviceId) {
        var folders=folders();var items=items();var drafts=drafts();
        if(trash) {
            folders.removeIf(f->f.trashedAt==null);items.removeIf(f->f.trashedAt==null);drafts.removeIf(f->f.trashedAt==null);
        }
        List<Edition> versions=trash?List.of():editions();
        if (!trash) {
            var removed=new HashSet<String>();
            versions.removeIf(e->PersonalRetention.purged(e)&&removed.add(e.editionId));
            drafts.removeIf(d->removed.contains(d.editionId));
            PersonalRetention.decorate(this,versions,deviceId);
        }
        return new Snapshot(space,""+seq,""+seq,null,folders,items,versions,drafts);
    }
    private void checkParent(String parent,String folder) {
        Set<String> visited=new HashSet<>();
        visited.add(folder);
        for(String p=parent;p!=null;p=folder(p).parentId) { check(visited.add(p),"目录不能移到自身或其子目录",409); }
    }
    Folder createFolder(String key,String parent,String name,String source) {
        Folder f=new Folder();
        f.folderId=id(key);f.parentId=parent;f.name=text(name,"目录名",150);f.outlineSourceKey=source;
        save(f);return f;
    }
    private void mark(Row row,String group,String stamp) {
        row.trashedAt=stamp;row.trashGroup=group;save(row);
    }
    private void trash(Row root,boolean keep) {
        String stamp=Instant.now().toString(),group=uuid();
        Set<String> deletedItems=new HashSet<>();
        if(root instanceof Folder parent){
            var rows=folders();var files=items();
            if(keep){
                for(var r:rows) { if(parent.key().equals(r.parentId)&&r.trashedAt==null){r.parentId=parent.parentId;save(r);} }
                for(var r:files) { if(parent.key().equals(r.folderId)&&r.trashedAt==null){r.folderId=parent.parentId;save(r);} }
            }else{
                var deleted=new HashSet<String>();deleted.add(root.key());
                boolean more;
                do {
                    more=false;
                    for(var r:rows) { if(r.trashedAt==null && deleted.contains(r.parentId) && deleted.add(r.key())){
                        mark(r,group,stamp);more=true;
                    } }
                }while(more);
                for(var r:files) { if(r.trashedAt==null && deleted.contains(r.folderId)){
                    mark(r,group,stamp);deletedItems.add(r.key());
                } }
            }
        }
        if(root instanceof Item) { deletedItems.add(root.key()); }
        if(!deletedItems.isEmpty()) { for(var r:drafts()) { if(r.trashedAt==null&&deletedItems.contains(r.itemId)) { mark(r,group,stamp); } } }
        mark(root,group,stamp);
    }
    private static String parent(Row row){
        if(row instanceof Folder f) { return f.parentId; }
        return row instanceof Item i?i.folderId:((Draft)row).itemId;
    }
    private Row restore(Row root) {
        if (root instanceof Draft d && d.editionId!=null) { edition(d.editionId); }
        String group=root.trashGroup;
        check(group!=null,"该内容未回收",409);
        Map<String,Folder> folders=new LinkedHashMap<>();
        folders().forEach(f->folders.put(f.folderId,f));
        Map<String,Item> items=new LinkedHashMap<>();
        items().forEach(i->items.put(i.itemId,i));
        var rows=new ArrayList<Row>(folders.values());rows.addAll(items.values());rows.addAll(drafts());
        Row restored=root;
        for(Row r:rows) { if(group.equals(r.trashGroup)){
            String key=parent(r);
            Row owner=r instanceof Draft?items.get(key):folders.get(key);
            if(root.kind().equals(r.kind()) && root.key().equals(r.key())){
                check(owner==null||!group.equals(owner.trashGroup),"请先恢复所属目录或资料",409);
                restored=r;
            }
            if(key!=null && (owner==null || owner.trashedAt!=null && !group.equals(owner.trashGroup))){
                check(!(r instanceof Draft),"请先恢复手稿所属资料",409);
                if(r instanceof Folder f) { f.parentId=null; }else { ((Item)r).folderId=null; }
            }
        } }
        for(Row r:rows) { if(group.equals(r.trashGroup)) { mark(r,null,null); } }
        return restored;
    }
    Receipt operation(Operation r) {
        String action=text(r.action,"操作",32);
        if(action.equals("folder.create")){
            checkFolder(r.parentId);
            String source=r.outlineSourceKey==null?null:"client:"+text(r.outlineSourceKey,"来源",256);
            if(source!=null) { for(var f:folders()) { if(source.equals(f.outlineSourceKey)) { return Receipt.of(f); } } }
            return Receipt.of(createFolder(r.folderId,r.parentId,r.name,source));
        }
        boolean active=!action.endsWith(".restore");
        Row row=switch(action.split("[.]",2)[0]){
            case "folder" -> db.row(space,"folder",r.folderId,Folder.class,active);
            case "item" -> db.row(space,"item",r.itemId,Item.class,active);
            case "draft" -> db.row(space,"draft",r.draftId,Draft.class,active);
            default -> throw new ServiceException("操作类型不支持",400);
        };
        check(number(r.baseRowVersion)==number(row.rowVersion),"版本已更新，请刷新后重试",409);
        switch(action){
            case "folder.rename" -> ((Folder)row).name=text(r.name,"目录名",150);
            case "folder.move" -> {
                check(r.parentPresent,"缺少目标位置",400);
                checkParent(r.parentId,row.key());((Folder)row).parentId=r.parentId;
            }
            case "item.update" -> update((Item)row,r);
            case "item.trash","folder.trash","draft.trash" -> {trash(row,Boolean.TRUE.equals(r.keepContents));return Receipt.of(row);}
            case "item.restore","folder.restore","draft.restore" -> {return Receipt.of(restore(row));}
            default -> throw new ServiceException("操作类型不支持",400);
        }
        save(row);return Receipt.of(row);
    }
    private void update(Item i,Operation r) {
        if(r.title!=null) { i.title=text(r.title,"标题",256); }
        if(r.typeCode!=null) { i.typeCode=type(r.typeCode); }
        if(r.favorite!=null) { i.favorite=r.favorite; }
        if(r.folderPresent){checkFolder(r.folderId);i.folderId=r.folderId;}
        if(r.draftPresent){
            if(r.lastDraftId!=null) {
                Draft target=draft(r.lastDraftId);
                check(i.itemId.equals(target.itemId),"手稿不属于该资料",409);
                if (target.editionId!=null) { edition(target.editionId); }
            }
            i.lastDraftId=r.lastDraftId;
        }
    }
}
