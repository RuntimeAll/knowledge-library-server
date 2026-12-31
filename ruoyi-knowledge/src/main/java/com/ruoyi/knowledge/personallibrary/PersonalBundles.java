package com.ruoyi.knowledge.personallibrary;

import static com.ruoyi.knowledge.personallibrary.LibraryData.check;
import static com.ruoyi.knowledge.personallibrary.LibraryData.id;
import static com.ruoyi.knowledge.personallibrary.LibraryData.oneOf;
import com.ruoyi.knowledge.personallibrary.LibraryModels.NewEdition;
import com.ruoyi.knowledge.personallibrary.LibraryModels.NewItem;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Receipt;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Slot;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Write;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Only called from transact, under the owner's lock. No public item for a companion. */
public final class PersonalBundles {
    private PersonalBundles() {}
    public record Part(String blobId, String sha256) {}
    public static final class Bundle extends Write {
        public String itemId, editionId, mode, baseEditionId, baseSetId, folderId, title, typeCode;
        public Part main, answer, analysis;
    }

    private static Slot verify(PersonalBlobs blobs, LibraryTransaction t, Bundle b, String role, Part part) {
        check(part != null, "题面、答案和解析需同时提交", 400);
        var file = blobs.require(t.space, id(part.blobId()), "PDF");
        check(file.hash().equals(part.sha256()) && "application/pdf".equals(file.mime()), "配套文件摘要或格式不匹配",409);
        return new Slot(role,file.id(),null,file.hash(),Long.toString(file.size()),null,file.mime(),b.itemId,b.editionId);
    }

    static Receipt publish(PersonalEditions editions, PersonalBlobs blobs, LibraryTransaction t, Bundle b) {
        id(b.itemId);
        id(b.editionId);
        String mode=oneOf(b.mode,"CREATE","APPEND","REPAIR");
        var main=verify(blobs,t,b,"MAIN",b.main);
        var answer=verify(blobs,t,b,"ANSWER_ONLY",b.answer);
        var analysis=verify(blobs,t,b,"ANSWER_INLINE",b.analysis);
        check(!main.sha256().equals(answer.sha256()) && !main.sha256().equals(analysis.sha256()),
                "不能把题面作为答案或解析",400);
        var files=new ArrayList<>(List.of(main,answer,analysis));
        if (!"REPAIR".equals(mode)) {
            check(b.baseSetId==null,"新题面不能带入旧配套",409);
        }
        if ("CREATE".equals(mode)) {
            check(b.baseEditionId==null,"首次交付不应指定历史版",400);
            var req=new NewItem();
            req.itemId=b.itemId;req.source="CODEX";req.title=b.title;req.typeCode=b.typeCode;
            req.format="PDF";req.folderId=b.folderId;req.editionId=b.editionId;req.blobId=main.blobId();
            editions.create(t,req);
        } else {
            var item=t.item(b.itemId);
            check("CODEX".equals(item.source) && "PDF".equals(item.format) && item.sourceWorkId==null,
                    "仅允许更新本人的制作端资料",403);
            var base=t.edition(id(b.baseEditionId));
            check(item.itemId.equals(base.itemId),"版次不属于该资料",409);
            check(!"RECYCLED".equals(base.retentionState),"请先恢复本版资料",409);
            var old=PersonalEditions.main(base);
            if ("APPEND".equals(mode)) {
                check(!old.sha256().equals(main.sha256()),"题面未变化，请在原版修订配套",409);
                var req=new NewEdition();
                req.baseEditionId=b.baseEditionId;req.editionId=b.editionId;req.blobId=main.blobId();
                editions.append(t,b.itemId,req);
            } else {
                check(b.editionId.equals(base.editionId) && main.blobId().equals(old.blobId())
                    && main.sha256().equals(old.sha256()),"指定题面不匹配",409);
                check(Objects.equals(base.answerSetId,b.baseSetId),"配套已更新，请刷新",409);
                check(base.files.stream().allMatch(s -> b.editionId.equals(s.editionId())
                    && b.itemId.equals(s.itemId()) || PersonalCompanions.generated(t.space,base,s)),
                    "请先核对人工关联的配套",409);
                // A pre-inbox client does not know about extra delivery attachments.
                files.set(0,old);
                base.files.stream().filter(f -> f.slot().startsWith("ATTACHMENT_")).forEach(files::add);
                if (base.files.equals(files)) { return Receipt.of(base); }
            }
        }
        var e=t.edition(b.editionId);
        PersonalEditions.saveAnswers(t,e,files);
        t.save(e);
        blobs.syncEdition(t.space,e);
        return Receipt.of(e);
    }
}
