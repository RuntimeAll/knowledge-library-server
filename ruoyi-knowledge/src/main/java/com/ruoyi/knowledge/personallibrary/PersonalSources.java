package com.ruoyi.knowledge.personallibrary;

import static com.ruoyi.knowledge.personallibrary.LibraryData.check;
import static com.ruoyi.knowledge.personallibrary.LibraryData.id;
import static com.ruoyi.knowledge.personallibrary.LibraryData.number;
import static com.ruoyi.knowledge.personallibrary.LibraryData.optional;
import static com.ruoyi.knowledge.personallibrary.LibraryData.type;
import static com.ruoyi.knowledge.personallibrary.LibraryData.uuid;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.SecurityUtils;
import com.ruoyi.knowledge.domain.KbOutlineNode;
import com.ruoyi.knowledge.layout.IKbRenderService;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Edition;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Folder;
import com.ruoyi.knowledge.personallibrary.LibraryModels.FromProduct;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Item;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Operation;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Receipt;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Slot;
import com.ruoyi.knowledge.personallibrary.LibraryModels.ShelfPage;
import com.ruoyi.knowledge.productlibrary.ProductLibraryModels.ContentFile;
import com.ruoyi.knowledge.productlibrary.ProductLibraryQueryService;
import com.ruoyi.knowledge.service.IKbOutlineService;
import com.ruoyi.knowledge.storage.IKbAssetService;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.stereotype.Component;

@Component
final class PersonalSources {
    private final IKbOutlineService outlines;
    private final ProductLibraryQueryService products;
    private final IKbRenderService renders;
    private final IKbAssetService assets;
    private final PersonalShelf shelf;
    PersonalSources(IKbOutlineService outlines,ProductLibraryQueryService products,IKbRenderService renders,
                    IKbAssetService assets,PersonalShelf shelf) {
        this.shelf=shelf;
        this.outlines=outlines;this.products=products;this.renders=renders;this.assets=assets;
    }
    private String generated(LibraryTransaction t,String source,String parent,String name,Map<String,Folder> existing,
                             java.util.List<Folder> folders){
        var row=existing.get(source);
        if(row==null) {
            row=ShelfPaths.bindOrCreate(t,folders,parent,new LibraryModels.ShelfNode(source,name));
            existing.put(source,row);
        }
        return row.trashedAt==null?row.folderId:null;
    }
    Receipt generate(LibraryTransaction t,Operation r){
        var book=outlines.get(number(r.outlineId));
        check("CONFIRMED".equals(book.getStatus()) && "TEXTBOOK".equals(book.getCatalogKind()),"请使用已确认教材",403);
        check((r.subject==null || r.subject.equals(book.getSubject())) &&
              (r.grade==null || r.grade.equals(book.getGrade())) &&
              (r.term==null || r.term.equals(book.getTerm())) &&
              (r.textbookVersion==null || r.textbookVersion.equals(book.getTextbookVersion())),"教材与所选范围不符",409);
        String parent=optional(r.parentId);t.checkFolder(parent);
        Map<String,Folder> existing=new HashMap<>();
        var folders=t.folders();
        for(var row:folders) { if(row.outlineSourceKey!=null) { existing.put(row.outlineSourceKey,row); } }
        String subject=book.getSubject();
        String label=ShelfPaths.subjectName(subject);
        if(parent==null) { parent=generated(t,"subject:"+subject,null,label,existing,folders); }
        check(parent!=null,"先恢复已回收的学科目录",409);
        String name=ShelfPaths.bookName(book.getGrade(),book.getTerm(),book.getTitle());
        String prefix="outline:"+book.getId();
        String root=generated(t,prefix,parent,name,existing,folders);
        check(root!=null,"先恢复已回收的册次",409);
        // Validate the original graph, but only materialize top-level chapters/units in the personal space.
        Set<Long> parents=new HashSet<>();
        parents.add(0L);
        var pending=new ArrayList<>(book.getNodes());
        pending.sort(Comparator.comparing(KbOutlineNode::getSortOrder,Comparator.nullsLast(Comparator.naturalOrder())));
        while(!pending.isEmpty()){
            int initial=pending.size();
            for(var it=pending.iterator();it.hasNext();){
                var n=it.next(); Long relation=Objects.requireNonNullElse(n.getParentId(),0L);
                if(!parents.contains(relation)) { continue; }
                check(n.getId()!=null && parents.add(n.getId()),"教材节点无效或重复，未创建",409);
                if(relation==0L) { generated(t,prefix+":"+n.getId(),root,n.getTitle(),existing,folders); }
                it.remove();
            }
            check(pending.size()<initial,"教材目录不完整，未创建",409);
        }
        return Receipt.of(t.folder(root));
    }
    private void permission(){
        check(SecurityUtils.hasPermi("knowledge:product:query") && SecurityUtils.hasPermi("knowledge:asset:download"),
                "当前账号无权读取书架文件",403);
    }
    private ContentFile verify(String work,ContentFile expected){
        var file=products.file(work,expected.id());
        check(file.available() && Objects.equals(file.assetId(),expected.assetId()) && Objects.equals(file.sha256(),expected.sha256()),"成员文件已变化",409);
        Long asset=Long.valueOf(file.assetId());
        renders.assertAssetDownload(asset);
        var stored=assets.requireReady(asset);
        check(Objects.equals(stored.getSha256(),expected.sha256()) && stored.getFileSize()==expected.size(),"成员摘要或大小不符",409);
        return file;
    }
    ShelfPage shelf(int page, int size, String q, String folder, String resource, boolean withFacets) {
        permission();
        check(SecurityUtils.hasPermi("knowledge:product:list"),"当前账号无权访问书架",403);
        return withFacets ? shelf.browse(page, size, q, folder, resource) : shelf.list(page, size);
    }

    Receipt join(LibraryTransaction t,FromProduct r){
        permission();
        if (Boolean.TRUE.equals(r.followShelf)) { return follow(t, shelf.select(r)); }
        String work=id(r.workId),version=id(r.workVersionId),member=id(r.mainMemberId);
        var detail=products.detail(work);
        var edition=products.version(work,version);
        ContentFile main=edition.files().stream().filter(f->member.equals(f.id()) && "MAIN".equals(f.role())).findFirst()
                .orElseThrow(()->new ServiceException("版本或主文件不匹配",409));
        verify(work,main);
        check("application/pdf".equalsIgnoreCase(main.contentType()),"只支持书架中的 PDF 主文件",400);
        var item=t.items().stream().filter(i->work.equals(i.sourceWorkId)).findFirst().orElse(null);
        if(item==null){
            t.checkFolder(r.folderId);
            item=new Item();item.itemId=uuid();item.folderId=r.folderId;item.title=detail.title();item.format="PDF";
            item.typeCode=r.typeCode==null?"其他":type(r.typeCode);item.source="PRODUCT";item.sourceWorkId=work;
        }
        check(item.trashedAt==null,"先恢复这份资料",409);
        for(var old:t.editions()) { if(item.itemId.equals(old.itemId) && version.equals(old.workVersionId)) {
            t.edition(old.editionId);
            return Receipt.of(old);
        } }
        var e=new Edition();e.editionId=uuid();e.itemId=item.itemId;e.versionLabel="v"+edition.versionNo();
        e.workId=work;e.workVersionId=version;e.files=new ArrayList<>();
        Set<String> slots=new HashSet<>();
        for(var file:edition.files()){
            if(!member.equals(file.id())){
                if(!member.equals(file.answerForId()) || !Set.of("ANSWER_INLINE","ANSWER_ONLY").contains(file.role()) || !file.available()) { continue; }
                try{verify(work,file);}catch(ServiceException unavailable){continue;}
            }
            String slot=slots.add(file.role())?file.role():file.role()+"-"+file.id();
            e.files.add(slot(e, slot, file));
        }
        if(e.files.size()>1) { PersonalEditions.saveAnswers(t,e,e.files); }
        t.save(e);
        if(item.latestEditionId==null || version.equals(detail.currentVersion().id())) { item.latestEditionId=e.editionId; }
        t.save(item);return Receipt.of(e);
    }
    private static Slot slot(Edition edition, String name, ContentFile file) {
        return new Slot(name, null, file.id(), file.sha256(), ""+file.size(), file.pageCount(),
                file.contentType(), edition.itemId, edition.editionId);
    }

    static String personalType(String type) {
        return switch (type) {
            case "WORKSHEET", "DAILY_PRACTICE", "SPECIAL_PRACTICE", "VARIANT_PRACTICE" -> "练习";
            case "EXAM_PAPER" -> "试卷";
            case "HANDOUT" -> "讲义";
            default -> "其他";
        };
    }

    // The caller holds the owner's write lock. A stale or inaccessible member aborts the whole join.
    Receipt follow(LibraryTransaction tx, PersonalShelf.Selection selected) {
        var work = selected.row();
        var item = tx.items().stream().filter(i -> work.id().equals(i.sourceWorkId)).findFirst().orElse(null);
        if (item == null) {
            item = new Item();
            item.itemId = uuid();
            item.title = work.title();
            item.format = "PDF";
            item.source = "PRODUCT";
            item.sourceWorkId = work.id();
            item.resourceType = work.resourceType();
            item.typeCode = personalType(work.resourceType());
            item.folderId = ShelfPaths.folder(tx, work.path());
        } else {
            check(item.trashedAt == null, "请先恢复这份资料", 409);
            tx.checkFolder(item.folderId);
        }
        Map<String, Edition> previous = new HashMap<>();
        for (var e : tx.editions()) {
            if (item.itemId.equals(e.itemId)) { previous.put(e.workVersionId, e); }
        }
        Edition current = null;
        for (var version : selected.versions()) {
            Edition e = previous.get(version.id());
            // Re-following the shelf must not resurrect a personally discarded version.
            if (e != null && (PersonalTrash.manual(e) || PersonalRetention.purged(e))) { continue; }
            boolean fresh = e == null;
            if (fresh) {
                e = new Edition();
                e.editionId = uuid();
                e.itemId = item.itemId;
                e.workId = work.id();
                e.workVersionId = version.id();
                e.versionLabel = "v" + version.number();
                e.files = new ArrayList<>();
                e.files.add(slot(e, "MAIN", verify(work.id(), version.main())));
            }
            // Even an explicitly cleared answer set has an ID. Never overwrite that teacher decision.
            boolean fill = e.answerSetId == null && e.files.size() == 1 && !version.answers().isEmpty();
            if (fill) {
                var main = e.files.get(0);
                check(version.main().id().equals(main.memberId()) && version.main().sha256().equals(main.sha256()),
                        "原稿与书架主件不一致，请重新核对", 409);
                var files = new ArrayList<>(e.files);
                var roles = new HashSet<String>();
                for (var answer : version.answers()) {
                    String role = roles.add(answer.role()) ? answer.role() : answer.role() + "-" + answer.id();
                    files.add(slot(e, role, verify(work.id(), answer)));
                }
                PersonalEditions.saveAnswers(tx, e, files);
            }
            if (fresh || fill) { tx.save(e); }
            if (version.id().equals(work.currentVersionId())) { current = e; }
        }
        check(current != null, "当前版不可用，请刷新重试", 409);
        if (!current.editionId.equals(item.latestEditionId)) {
            item.latestEditionId = current.editionId;
            tx.save(item);
        }
        var receipt = Receipt.of(current);
        receipt.folderId = item.folderId;
        receipt.title = item.title;
        receipt.typeCode = item.typeCode;
        return receipt;
    }

    PersonalLibraryService.FileStream download(Edition edition,Slot slot){
        permission();
        String work=id(edition.workId);
        var view=products.version(work,id(edition.workVersionId));
        var member=view.files().stream().filter(f->f.id().equals(slot.memberId()) && f.sha256().equals(slot.sha256()))
                .findFirst().orElseThrow(()->new ServiceException("找不到对应的版本成员",404));
        var file=verify(work,member);
        return new PersonalLibraryService.FileStream(file.contentType(),file.size(),file.sha256(),out->{
            try(var body=assets.openContent(Long.valueOf(file.assetId()))){body.transferTo(out);}
        });
    }
}
