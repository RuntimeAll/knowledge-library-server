package com.ruoyi.knowledge.personallibrary;

import static com.ruoyi.knowledge.personallibrary.LibraryData.check;
import static com.ruoyi.knowledge.personallibrary.LibraryData.id;
import static com.ruoyi.knowledge.personallibrary.LibraryData.oneOf;
import static com.ruoyi.knowledge.personallibrary.LibraryData.optional;
import static com.ruoyi.knowledge.personallibrary.LibraryData.text;
import static com.ruoyi.knowledge.personallibrary.LibraryData.type;
import static com.ruoyi.knowledge.personallibrary.LibraryData.uuid;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.personallibrary.LibraryModels.AnswerSet;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Companion;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Copy;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Edition;
import com.ruoyi.knowledge.personallibrary.LibraryModels.FileRef;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Item;
import com.ruoyi.knowledge.personallibrary.LibraryModels.NewEdition;
import com.ruoyi.knowledge.personallibrary.LibraryModels.NewItem;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Receipt;
import com.ruoyi.knowledge.personallibrary.LibraryModels.SetAnswers;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Slot;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Component;

@Component
final class PersonalEditions {
    private final PersonalSources sources;
    private final PersonalBlobs blobs;
    PersonalEditions(PersonalSources sources,PersonalBlobs blobs){this.sources=sources;this.blobs=blobs;}

    static Slot main(Edition e) {
        return e.files.stream().filter(f->"MAIN".equals(f.slot())).findFirst()
                .orElseThrow(()->new ServiceException("缺少原始底稿",409));
    }
    private static Edition resolve(LibraryTransaction t,String item,String edition) {
        t.item(item);
        Edition e=t.edition(edition);
        check(item.equals(e.itemId),"文件与版次不匹配",409);
        return e;
    }
    private PersonalLibraryService.FileStream fetch(LibraryTransaction t,Edition e,Slot file){
        if(file.blobId()!=null){
            blobs.require(t.space,file.blobId(),PersonalBlobs.purpose(file));
            return blobs.download(t.space,file.blobId());
        }
        return sources.download(e,file);
    }
    PersonalLibraryService.FileStream download(LibraryTransaction t,String edition,String slot) {
        var e=t.edition(edition);t.item(e.itemId);
        check(!"RECYCLED".equals(e.retentionState),"请先恢复本版资料",409);
        Slot file=e.files.stream().filter(s->slot.equals(s.slot())).findFirst()
                .orElseThrow(()->new ServiceException("此版无对应文件",404));
        // Private slots have their own immutable reference after R4. A moved or trashed
        // source item must not invalidate a clean copy. Public members still check source rights.
        if(file.blobId()==null && file.editionId()!=null && !file.editionId().equals(edition)){
            e=resolve(t,file.itemId(),file.editionId());
            Slot target=main(e);
            check(Objects.equals(file.sha256(),target.sha256()),"配套文件已变化",409);
            file=target;
        }
        return fetch(t,e,file);
    }
    static void saveAnswers(LibraryTransaction t,Edition e,List<Slot> files) {
        saveAnswers(t, e, files, uuid());
    }
    static void saveAnswers(LibraryTransaction t, Edition e, List<Slot> files, String setId) {
        AnswerSet set=new AnswerSet();
        set.answerSetId=id(setId);set.editionId=e.editionId;set.previousSetId=e.answerSetId;set.files=List.copyOf(files);
        t.save(set);e.answerSetId=set.answerSetId;e.files=set.files;
    }
    // One personal PDF, one immutable base, one slot. The owner lock also covers publishing the set.
    Receipt companion(LibraryTransaction t,String edition,Companion r){
        String role=oneOf(r.slot,"ANSWER_ONLY","ANSWER_INLINE");
        Item item=t.item(id(r.itemId));
        check("PDF".equals(item.format),"请选择个人资料中的 PDF",400);
        Edition e=t.edition(id(edition));
        check(item.itemId.equals(e.itemId),"文件与版次不匹配",409);
        check(!"RECYCLED".equals(e.retentionState),"请先恢复本版资料",409);
        check(r.setPresent && Objects.equals(r.baseSetId,e.answerSetId),"答案配置已更新，请刷新后重试",409);
        String original=main(e).sha256();
        check(original!=null && original.equals(r.mainSha256),"指定题面不匹配",409);
        var file=blobs.require(t.space,id(r.blobId),"PDF");
        check(file.hash().equals(r.sha256) && "application/pdf".equals(file.mime()),"配套文件摘要或格式不匹配",409);
        check(!original.equals(file.hash()),"请勿将题面作为配套",400);
        var part=new Slot(role,file.id(),null,file.hash(),Long.toString(file.size()),null,file.mime(),e.itemId,e.editionId);
        var files=new ArrayList<>(e.files);
        var prior=files.stream().filter(s->role.equals(s.slot())).findFirst();
        if(prior.isPresent()){
            if(part.equals(prior.get()) && e.answerSetId!=null) { return Receipt.of(e); }
            files.set(files.indexOf(prior.get()),part);
        } else { files.add(part); }
        saveAnswers(t,e,files);
        t.save(e);
        blobs.syncEdition(t.space,e);
        return Receipt.of(e);
    }

    Receipt assign(LibraryTransaction t,String edition,SetAnswers r){
        var e=t.edition(edition);
        check(!"FILE".equals(t.item(e.itemId).format), "该文件不支持 PDF 配套", 400);
        check(!"RECYCLED".equals(e.retentionState),"请先恢复本版资料",409);
        check(r.setPresent && Objects.equals(r.baseSetId,e.answerSetId),"答案配置已更新，请刷新后重试",409);
        check(r.answers!=null && r.answers.size()<=2,"请指定配套文件",400);
        var files=new ArrayList<Slot>();files.add(main(e).as("MAIN",e.itemId,e.editionId));
        e.files.stream().filter(s -> s.slot().startsWith("ATTACHMENT_")).forEach(files::add);
        var seen=new HashSet<String>();
        for(var answer:r.answers){
            check(answer!=null,"缺少答案引用",400);
            String slot=oneOf(answer.slot(),"ANSWER_INLINE","ANSWER_ONLY");
            check(seen.add(slot),"当前配套用途重复",400);
            if(e.itemId.equals(answer.itemId())){
                check(e.editionId.equals(answer.editionId()),"不能跨版本借用自己的配套",409);
                files.add(e.files.stream().filter(s->slot.equals(s.slot()) && (PersonalCompanions.generated(t.space,e,s)
                        || (e.itemId.equals(s.itemId()) && e.editionId.equals(s.editionId())))).findFirst()
                        .orElseThrow(()->new ServiceException("原配套已变化",409)));
                continue;
            }
            Edition target=resolve(t,answer.itemId(),answer.editionId());
            Slot selected=main(target);
            check("application/pdf".equalsIgnoreCase(selected.mimeType()), "请选择 PDF 配套", 400);
            fetch(t,target,selected);
            files.add(selected.as(slot,target.itemId,target.editionId));
        }
        saveAnswers(t,e,files);
        t.save(e);blobs.syncEdition(t.space,e);return Receipt.of(e);
    }

    // No draft/preview/attachment references are accepted from the client.
    Receipt copy(LibraryTransaction t,Copy r){
        Item source=t.item(id(r.sourceItemId));
        Item dest=new Item();dest.itemId=id(r.itemId);
        t.checkFolder(r.folderId);dest.folderId=r.folderId;
        dest.title=text(r.title,"文件标题",256);dest.source=oneOf(r.source,"IPAD","WEB");
        dest.format=source.format;dest.typeCode=source.typeCode;
        dest.copiedFrom=new FileRef(source.itemId,optional(r.sourceEditionId));
        if("NOTE".equals(source.format)){
            check(r.sourceEditionId==null && r.editionId==null && r.baseSetId==null,"纯笔记不使用 PDF 版次",400);
            t.save(dest);return Receipt.of(dest);
        }
        var origin=resolve(t,source.itemId,id(r.sourceEditionId));
        check(!r.setPresent || Objects.equals(r.baseSetId,origin.answerSetId),"答案配置已变动，请核对副本配套",409);
        var clean=new Edition();clean.editionId=id(r.editionId);clean.itemId=dest.itemId;
        clean.versionLabel="v1";clean.workId=origin.workId;clean.workVersionId=origin.workVersionId;
        clean.files=new ArrayList<>();
        for(var part:origin.files){
            download(t,origin.editionId,part.slot());
            boolean same=part.blobId()!=null || part.editionId()==null || origin.editionId.equals(part.editionId());
            clean.files.add(same?part.as(part.slot(),clean.itemId,clean.editionId):part);
        }
        main(clean);
        dest.latestEditionId=clean.editionId;
        if(clean.files.size()>1) { saveAnswers(t,clean,clean.files); }
        t.save(clean);t.save(dest);
        blobs.syncEdition(t.space,clean);
        return Receipt.of(clean);
    }

    private Edition createPdf(LibraryTransaction t, Item item, String editionId, String blobId,
                              String label, String previous) {
        var file=blobs.require(t.space,id(blobId),"PDF");
        var edition=new Edition();
        edition.editionId=id(editionId);
        edition.itemId=item.itemId;
        edition.versionLabel=label;
        edition.previousEditionId=previous;
        edition.files=List.of(new Slot("MAIN",file.id(),null,file.hash(),""+file.size(),null,
                file.mime(),item.itemId,edition.editionId));
        t.save(edition);
        item.latestEditionId=edition.editionId;
        return edition;
    }

    // Replacing a source is explicit. Neither file names nor hashes choose the destination item.
    Receipt append(LibraryTransaction t,String itemId,NewEdition r) {
        var item=t.item(id(itemId));
        check(item.sourceWorkId==null && !"PRODUCT".equals(item.source),"书架原件请从书架加入指定版次",403);
        check("PDF".equals(item.format),"仅私人 PDF 支持追加版次",400);
        String previous=id(r.baseEditionId);
        check(previous.equals(item.latestEditionId),"文件已有新版，请刷新后核对",409);
        var base=resolve(t,item.itemId,previous);
        check(base.versionLabel!=null && base.versionLabel.matches("[vV][1-9][0-9]{0,9}"),"原版编号无效",409);
        String label="V"+(LibraryData.number(base.versionLabel.substring(1))+1);
        var edition=createPdf(t,item,r.editionId,r.blobId,label,previous);
        // lastDraftId, old drafts, old answer sets and other file metadata are deliberately retained.
        t.save(item);
        blobs.syncEdition(t.space,edition);
        return Receipt.of(edition);
    }

    Receipt create(LibraryTransaction t,NewItem r){
        var item=new Item();item.itemId=id(r.itemId);item.folderId=optional(r.folderId);
        t.checkFolder(item.folderId);
        item.format=oneOf(r.format,"PDF","NOTE");
        item.title=text(r.title,"标题",256);item.typeCode=type(r.typeCode);
        item.source=oneOf(r.source,"IPAD","WEB","CODEX");
        Edition edition=null;
        if("PDF".equals(item.format)){
            edition=createPdf(t,item,r.editionId,r.blobId,"CODEX".equals(item.source)?"V1":"v1",null);
        } else {
            check(!"CODEX".equals(item.source),"制作端只提交 PDF 原件",400);
            check(r.blobId==null && r.editionId==null,"笔记不使用 PDF 版次",400);
        }
        t.save(item);
        var receipt=Receipt.of(item);
        if(edition!=null) {
            blobs.syncEdition(t.space,edition);
            receipt.versionLabel=edition.versionLabel;
        }
        return receipt;
    }
}
