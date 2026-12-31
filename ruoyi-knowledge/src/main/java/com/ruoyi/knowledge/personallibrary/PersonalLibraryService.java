package com.ruoyi.knowledge.personallibrary;

import static com.ruoyi.knowledge.personallibrary.LibraryData.check;
import static com.ruoyi.knowledge.personallibrary.LibraryData.fingerprint;
import static com.ruoyi.knowledge.personallibrary.LibraryData.id;
import static com.ruoyi.knowledge.personallibrary.LibraryData.number;
import static com.ruoyi.knowledge.personallibrary.LibraryData.text;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.SecurityUtils;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Bootstrap;
import com.ruoyi.knowledge.personallibrary.LibraryModels.BootstrapResult;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Changes;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Commit;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Completed;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Companion;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Copy;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Draft;
import com.ruoyi.knowledge.personallibrary.LibraryModels.FromProduct;
import com.ruoyi.knowledge.personallibrary.LibraryModels.NewDraft;
import com.ruoyi.knowledge.personallibrary.LibraryModels.NewEdition;
import com.ruoyi.knowledge.personallibrary.LibraryModels.NewItem;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Operation;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Outlines;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Part;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Preview;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Receipt;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Revision;
import com.ruoyi.knowledge.personallibrary.LibraryModels.SetAnswers;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Snapshot;
import com.ruoyi.knowledge.personallibrary.LibraryModels.ShelfPage;
import com.ruoyi.knowledge.personallibrary.LibraryModels.SpaceRequest;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Upload;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Usage;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Write;
import java.io.IOException;
import java.io.OutputStream;
import java.util.HashSet;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class PersonalLibraryService {
    public interface Writer { void write(OutputStream stream) throws IOException; }
    public record FileStream(String mime,long length,String sha256,Writer body){}
    private final PersonalLibraryRepository db;
    private final PersonalSources sources;
    private final PersonalBlobs blobs;
    private final PersonalEditions editions;

    public PersonalLibraryService(PersonalLibraryRepository db,PersonalSources sources,PersonalBlobs blobs,PersonalEditions editions){
        this.db=db;this.sources=sources;this.blobs=blobs;this.editions=editions;
    }
    private LibraryTransaction space(String expected,boolean lock) {
        return db.open(SecurityUtils.getUserId(),expected,lock);
    }
    public BootstrapResult bootstrap(Bootstrap r) {
        id(r.deviceId());text(r.clientVersion(),"客户端版本",80);
        db.createSpace(SecurityUtils.getUserId());
        var t=space(null,true);
        return new BootstrapResult(t.space,""+t.seq);
    }
    @Transactional(readOnly=true)
    public Snapshot manifest(String expected,String device){
        var t=space(expected,false);
        return PersonalInbox.project(PersonalCompanions.project(t,t.snapshot(false,device)), 0);
    }

    @Transactional(readOnly=true)
    public Snapshot manifest(String expected, String device, boolean trash, int inboxProtocol) {
        var t = space(expected, false);
        var data = t.snapshot(trash, device);
        return PersonalInbox.project(trash ? data : PersonalCompanions.project(t, data), inboxProtocol);
    }

    @Transactional(readOnly=true)
    public InboxModels.Page inbox(String expected, int page, int size, String status, String resultId) {
        var t = space(id(expected), false);
        return db.inbox(t.space, page, size, status, resultId);
    }

    @Transactional(readOnly=true)
    public FileStream inboxFile(String expected, String deliveryId, String slot) {
        var t = space(id(expected), false);
        return PersonalInbox.file(t, editions, blobs, deliveryId, id(slot));
    }
    @Transactional(readOnly=true)
    public PersonalRetention.Report retention(String expected,String item){
        return PersonalRetention.report(space(id(expected),false),item);
    }
    @Transactional(readOnly=true)
    public Snapshot manifest(String expected,boolean trash){
        var t=space(expected,false);
        var data=t.snapshot(trash);
        return PersonalInbox.project(trash ? data : PersonalCompanions.project(t, data), 0);
    }
    @Transactional(readOnly=true)
    public Changes changes(String expected,String after){
        var t=space(expected,false);
        return new Changes(t.space,""+t.seq,number(after)!=t.seq);
    }
    @Transactional(readOnly=true)
    public Usage usage(){
        var t=space(null,false);return blobs.usage(t.space,t.quota);
    }
    @Transactional(readOnly=true)
    public Outlines outlines(int page,int size,String title){return db.outlines(page,size,title);}
    @Transactional(readOnly=true)
    public ShelfPage shelf(int page,int size){return sources.shelf(page,size,"","","",false);}
    @Transactional(readOnly=true)
    public ShelfPage shelf(int page, int size, String q, String folder, String resource) {
        return sources.shelf(page, size, q, folder, resource, true);
    }
    public Part part(String upload,int part,byte[] bytes){
        check(bytes.length<=PersonalBlobs.PART,"分段太大",413);
        return blobs.put(space(null,true).space,id(upload),part,bytes);
    }
    public Completed complete(String upload,SpaceRequest r){
        var t=space(id(r.spaceId()),true);
        return blobs.complete(t.space,id(upload),t.quota);
    }
    public FileStream file(String blob,String device,boolean readOnly){
        var t=space(null,!readOnly);
        var file=blobs.download(t.space,id(blob));
        if(!readOnly && "application/pdf".equals(file.mime())) { PersonalRetention.downloaded(t,null,blob,device); }
        return file;
    }
    public FileStream edition(String key,String slot,String device,boolean readOnly){
        boolean lease=!readOnly && "MAIN".equals(slot);
        var t=space(null,lease);
        var file=editions.download(t,key,slot);
        if(lease) { PersonalRetention.downloaded(t,key,null,device); }
        return file;
    }
    @Transactional(readOnly=true)
    public Revision revision(String draft,String rev){
        var t=space(null,false);
        var row=t.draft(draft);
        t.item(row.itemId);
        if (row.editionId!=null) { t.edition(row.editionId); }
        return db.revision(t.space,draft,rev);
    }
    public Receipt attachPreview(String draft,String rev,Preview r){
        var t=space(id(r.spaceId()),true);
        String blob=id(r.previewBlobId());
        var row=t.draft(draft);t.item(row.itemId);
        if (row.editionId!=null) { t.edition(row.editionId); }
        var existing=db.revision(t.space,draft,rev);
        check(existing.previewBlobId()==null || blob.equals(existing.previewBlobId()),"此修订已有预览",409);
        if(existing.previewBlobId()==null){
            blobs.reference(t.space,blob,"draft",draft,"PREVIEW");
            db.preview(t.space,draft,rev,blob);
            if(row.headRevision.equals(rev)){
                row.previewBlobId=blob;t.save(row);db.publish(t);
            }
        }
        Receipt receipt=Receipt.of(row);
        receipt.revision=rev;receipt.previewBlobId=blob;receipt.seq=""+t.seq;
        return receipt;
    }

    // One owner lock serializes writes and replay checks. Failed operations never advance the watermark.
    public Receipt transact(String path,String target,Write request){
        var t=space(id(request.spaceId),true);
        String op=id(request.opId);id(request.deviceId);
        String hash=fingerprint(path+"/"+target,request);
        Receipt result=db.replay(t.space,op,hash);
        if(result==null){
            long first=t.seq;
            result=switch(path){
                case "operations" -> {
                    Operation r=(Operation)request;
                    yield "folder.generate".equals(r.action)?sources.generate(t,r):t.operation(r);
                }
                case "inbox" -> PersonalInbox.deliver(t, editions, blobs, (InboxModels.Delivery) request);
                case "inbox/actions" -> PersonalInbox.action(t, editions, blobs, target, (InboxModels.Action) request);
                case "bundles" -> PersonalBundles.publish(editions,blobs,t,(PersonalBundles.Bundle)request);
                case "items" -> editions.create(t,(NewItem)request);
                case "items/editions" -> editions.append(t,target,(NewEdition)request);
                case "items/copy" -> editions.copy(t,(Copy)request);
                case "companion" -> editions.companion(t,target,(Companion)request);
                case "answers" -> editions.assign(t,target,(SetAnswers)request);
                case "items/from-product" -> sources.join(t,(FromProduct)request);
                case "drafts" -> createDraft(t,(NewDraft)request);
                case "revisions" -> commit(t,target,(Commit)request);
                case "uploads" -> blobs.begin(t.space,(Upload)request);
                case "retention" -> PersonalRetention.process(t,(PersonalRetention.Request) request);
                default -> throw new ServiceException("未定义的操作",400);
            };
            if(result.deliveryId == null && !"uploads".equals(path) && !"retention".equals(path) &&
                    (first!=t.seq || request instanceof NewDraft)) {
                PersonalRetention.afterWrite(t,request,target);
            }
            if(first!=t.seq) { db.publish(t); }
            result.opId=op;result.seq=""+t.seq;result.spaceId=t.space;
            db.remember(result,hash);
        } else if ("uploads".equals(path) && db.retiredUpload(t.space,result.uploadId)) {
            // Re-validate size, hash and purpose on an exact replay of a physically retired upload.
            result=blobs.begin(t.space,(Upload)request);
            result.opId=op;result.seq=""+t.seq;result.spaceId=t.space;
            db.replaceRetiredUpload(result,hash);
        } else if (result.deliveryId != null) {
            // Reply with the authoritative disposition even when a second device acted after a lost reply.
            result = db.row(t.space, "inbox", result.deliveryId, InboxModels.Entry.class, true).receipt();
            result.opId = op;
            result.spaceId = t.space;
            result.seq = Long.toString(t.seq);
        } else if (result.editionId!=null && !"retention".equals(path)) {
            // Historical idempotency receipts must never resurrect an expired base.
            t.edition(result.editionId);
        }
        if("uploads".equals(path)) { blobs.status(t.space,result); }
        return result;
    }
    private Receipt createDraft(LibraryTransaction t,NewDraft r){
        var item=t.item(r.itemId);
        check(!"FILE".equals(item.format), "该文件不支持 PDF 手稿", 400);
        if(r.editionId==null) { check("NOTE".equals(item.format),"缺少版次",400); }
        else { check(r.itemId.equals(t.edition(r.editionId).itemId),"版次不属于该资料",409); }
        boolean primary=Boolean.TRUE.equals(r.isPrimary);
        if(primary) { for(var d:t.drafts()){
            if(d.isPrimary && r.itemId.equals(d.itemId) && Objects.equals(r.editionId,d.editionId) && d.trashedAt==null){
                return Receipt.of(d);
            }
        } }
        Draft d=new Draft();d.draftId=id(r.draftId);d.itemId=r.itemId;d.editionId=r.editionId;
        d.label=text(r.label,"手稿名",256);d.isPrimary=primary;d.headRevision="0";
        d.conflict=!primary && Boolean.FALSE.equals(r.selectOnCreate);
        t.save(d);
        if(!Boolean.FALSE.equals(r.selectOnCreate)){item.lastDraftId=d.draftId;t.save(item);}
        return Receipt.of(d);
    }
    private Receipt commit(LibraryTransaction t,String draft,Commit r){
        var row=t.draft(draft);
        var item=t.item(row.itemId);
        if (row.editionId!=null) { t.edition(row.editionId); }
        long base=number(r.baseRevision);
        check(base==number(row.headRevision),"手稿已更新，请保留两边的修改",409);
        var manifest=r.manifest;
        check(manifest!=null && manifest.isObject() && "mobile-ink".equals(manifest.path("format").asString(""))
                && "1.0".equals(manifest.path("version").asString("")),"手稿格式不支持",400);
        blobs.referenceDraftPart(t.space,draft,manifest.path("body"),"BODY");
        var attachments=manifest.path("assets");
        check(attachments.isMissingNode() || attachments.isArray() && attachments.size()<=2048,"手稿附件列表无效",400);
        var names=new HashSet<String>();
        if(attachments.isArray()) { for(var entry:attachments){
            String name=text(entry.path("name").asString(null),"附件名",255);
            check(!name.contains("/")&&!name.contains("\\")&&!name.contains(":")&&!name.equals(".")&&!name.equals("..")&&names.add(name),"附件名称无效或重复",400);
            blobs.referenceDraftPart(t.space,draft,entry,"ASSET");
        } }
        if(r.previewBlobId!=null) { blobs.reference(t.space,id(r.previewBlobId),"draft",draft,"PREVIEW"); }
        row.contentState=RetentionPolicy.state(row,manifest.path("contentState").asString("UNKNOWN"),!names.isEmpty());
        db.commit(t.space,draft,Math.addExact(base,1),r);
        row.previewBlobId=r.previewBlobId;row.headRevision=""+(base+1);t.save(row);
        if(!row.conflict && !draft.equals(item.lastDraftId)){item.lastDraftId=draft;t.save(item);}
        Receipt result=Receipt.of(row);result.revision=row.headRevision;
        return result;
    }
}
