package com.ruoyi.knowledge.personallibrary;

import static com.ruoyi.knowledge.personallibrary.LibraryData.check;
import static com.ruoyi.knowledge.personallibrary.LibraryData.id;
import static com.ruoyi.knowledge.personallibrary.LibraryData.text;
import static com.ruoyi.knowledge.personallibrary.LibraryData.uuid;

import com.ruoyi.knowledge.personallibrary.InboxModels.Delivery;
import com.ruoyi.knowledge.personallibrary.InboxModels.Entry;
import com.ruoyi.knowledge.personallibrary.InboxModels.Part;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Edition;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Item;
import com.ruoyi.knowledge.personallibrary.LibraryModels.NewEdition;
import com.ruoyi.knowledge.personallibrary.LibraryModels.NewItem;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Slot;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Validate the immutable delivery once. Validate the live destination again inside the save transaction. */
final class InboxEditions {
    private InboxEditions() {}

    private static Slot part(PersonalBlobs blobs, String space, Entry row, String role, Part part) {
        check(part != null, "缺少交付文件", 400);
        var upload = blobs.get(space, id(part.blobId()));
        boolean pdf = "application/pdf".equals(upload.mime());
        check(upload.ready() && upload.hash().equals(part.sha256())
                && (pdf ? "PDF" : "ASSET").equals(upload.purpose()), "交付文件未封存或用途、摘要不符", 409);
        check(!role.startsWith("ANSWER_") || pdf, "配套须为 PDF", 400);
        var name = part.fileName() == null ? role + (pdf ? ".pdf" : ".bin") : text(part.fileName(), "文件名", 255);
        check(!name.contains("/") && !name.contains("\\") && !name.contains(":")
                && !name.equals(".") && !name.equals(".."), "文件名不能带路径", 400);
        return new Slot(role, upload.id(), null, upload.hash(), Long.toString(upload.size()), null,
                upload.mime(), row.itemId, row.editionId, name);
    }

    static void verify(LibraryTransaction t, PersonalEditions editions, PersonalBlobs blobs,
                       Entry row, Delivery request) {
        var files = new ArrayList<Slot>();
        Slot main = main(t, blobs, row, request.main);
        files.add(main);
        if (request.answer != null) { files.add(part(blobs, t.space, row, "ANSWER_ONLY", request.answer)); }
        if (request.analysis != null) { files.add(part(blobs, t.space, row, "ANSWER_INLINE", request.analysis)); }
        if (files.size() > 1) {
            check("application/pdf".equals(main.mimeType()), "仅 PDF 题面支持答案和解析", 400);
            check(files.stream().skip(1).noneMatch(f -> main.sha256().equals(f.sha256())),
                    "不能把题面当成答案或解析", 400);
            row.answerSetId = uuid();
        }
        if ("REPAIR".equals(row.mode)) {
            check(request.setPresent && row.answerSetId != null
                    && (request.attachments == null || request.attachments.isEmpty()),
                    "补件须指定原配套号，并且只提交题面和要替换的答案或解析", 400);
        } else {
            check(row.baseSetId == null, "新题面不能带入旧配套", 409);
        }
        if (request.attachments != null) {
            check(request.attachments.size() <= 16, "附件最多 16 个", 400);
            int index = 0;
            for (var part : request.attachments) {
                files.add(part(blobs, t.space, row, "ATTACHMENT_" + (++index), part));
            }
        }
        row.files = List.copyOf(files);
        boolean create = "CREATE".equals(row.mode);
        t.db.checkWork(t.space, row.workKey, row.itemId, create);
        if (!"REPAIR".equals(row.mode)) {
            t.db.unused(t.space, "edition", row.editionId);
            check(t.db.announced(t.space, row.editionId) == null, "该版次已有交付，请核对原结果", 409);
        }
        if (create) {
            check(row.baseEditionId == null, "新资料不应指定历史版", 400);
            t.db.unused(t.space, "item", row.itemId);
        } else {
            var announced = t.db.announced(t.space, id(row.baseEditionId));
            if (announced != null && !"SAVED".equals(announced.status)) {
                check(row.workKey.equals(announced.workKey) && row.itemId.equals(announced.itemId),
                        "待收版与作品不匹配", 409);
                validateBase(row, announced.files.get(0), announced.answerSetId);
            } else {
                target(t, editions, row);
            }
        }
    }

    private static Slot main(LibraryTransaction t, PersonalBlobs blobs,
                             Entry row, Part request) {
        check(request != null, "缺少主件", 400);
        if (!"REPAIR".equals(row.mode) || request.blobId() != null) {
            return part(blobs, t.space, row, "MAIN", request);
        }
        // An authorized public book remains a member reference, never a private copy of the public bytes.
        var base = t.edition(id(row.baseEditionId));
        var original = PersonalEditions.main(base);
        check(row.itemId.equals(base.itemId) && original.blobId() == null && original.memberId() != null
                && original.sha256().equals(request.sha256()), "书架原件或摘要不匹配", 409);
        return new Slot("MAIN", null, original.memberId(), original.sha256(), original.size(), original.pages(),
                original.mimeType(), row.itemId, row.editionId, "MAIN.pdf");
    }

    private static void validateBase(Entry row, Slot base, String setId) {
        var main = row.files.get(0);
        if ("REPAIR".equals(row.mode)) {
            check(row.editionId.equals(row.baseEditionId) && Objects.equals(main.blobId(),base.blobId())
                    && Objects.equals(main.memberId(),base.memberId()) && main.sha256().equals(base.sha256()),
                    "配套对应的原题或版次不匹配", 409);
            check(Objects.equals(row.baseSetId, setId), "配套已更新，请先核对", 409);
        } else {
            check(!row.editionId.equals(row.baseEditionId) && !main.sha256().equals(base.sha256()),
                    "新版须提交新的版次和正文", 409);
            check(PersonalBlobs.purpose(main).equals(PersonalBlobs.purpose(base)), "新版文件类型不匹配", 409);
        }
    }

    private static void target(LibraryTransaction t, PersonalEditions editions, Entry row) {
        var item = t.item(row.itemId);
        if ("REPAIR".equals(row.mode)) {
            check("PDF".equals(item.format), "请核对原题资料", 409);
        } else {
            check("CODEX".equals(item.source) && item.sourceWorkId == null, "仅支持本人制作端资料", 403);
        }
        var base = t.edition(row.baseEditionId);
        check(row.itemId.equals(base.itemId) && row.baseEditionId.equals(item.latestEditionId)
                && !"RECYCLED".equals(base.retentionState), "目标版本已变化或回收，请核对后继续", 409);
        var original = PersonalEditions.main(base);
        validateBase(row, original, base.answerSetId);
        if (original.blobId() == null) {
            var authorized = editions.download(t, base.editionId, "MAIN");
            check(original.sha256().equals(authorized.sha256()), "书架原件已变化", 409);
        }
    }

    static void save(LibraryTransaction t, PersonalEditions editions, PersonalBlobs blobs, Entry row, String folder) {
        var main = row.files.get(0);
        boolean create = "CREATE".equals(row.mode);
        if (create) {
            t.checkFolder(folder);
        } else {
            check(folder == null, "采纳更新不能移动已有资料", 400);
            target(t, editions, row);
        }
        if (!"application/pdf".equals(main.mimeType())) {
            saveDocument(t, row, folder);
        } else if (create) {
            var first = new NewItem();
            first.itemId = row.itemId;
            first.editionId = row.editionId;
            first.title = row.title;
            first.typeCode = row.typeCode;
            first.format = "PDF";
            first.source = "CODEX";
            first.folderId = folder;
            first.blobId = main.blobId();
            editions.create(t, first);
        } else if ("APPEND".equals(row.mode)) {
            var next = new NewEdition();
            next.baseEditionId = row.baseEditionId;
            next.editionId = row.editionId;
            next.blobId = main.blobId();
            editions.append(t, row.itemId, next);
        }
        var edition = t.edition(row.editionId);
        var files = "REPAIR".equals(row.mode) ? merge(t, edition, row) : row.files;
        if (row.answerSetId != null) {
            PersonalEditions.saveAnswers(t, edition, files, row.answerSetId);
        } else {
            edition.files = files;
        }
        t.save(edition);
        blobs.syncEdition(t.space, edition);
        row.folderId = t.item(row.itemId).folderId;
        blobs.releaseDelivery(t.space, row.deliveryId);
    }

    private static List<Slot> merge(LibraryTransaction t, Edition base, Entry row) {
        var files = new ArrayList<>(base.files);
        for (var replacement : row.files) {
            if ("MAIN".equals(replacement.slot())) { continue; }
            var old = files.stream().filter(f -> f.slot().equals(replacement.slot())).findFirst();
            if (old.isPresent()) {
                var file = old.get();
                check((row.itemId.equals(file.itemId()) && row.editionId.equals(file.editionId()))
                        || PersonalCompanions.generated(t.space, base, file), "请先核对手动关联的配套", 409);
                files.set(files.indexOf(file), replacement);
            } else {
                files.add(replacement);
            }
        }
        return List.copyOf(files);
    }

    private static void saveDocument(LibraryTransaction t, Entry row, String folder) {
        var edition = new Edition();
        Item item;
        if ("CREATE".equals(row.mode)) {
            item = new Item();
            item.format = "FILE";
            item.source = "CODEX";
            item.title = row.title;
            item.typeCode = row.typeCode;
            item.itemId = row.itemId;
            item.folderId = folder;
            edition.versionLabel = "V1";
        } else {
            item = t.item(row.itemId);
            check("FILE".equals(item.format), "目标文件格式已变化", 409);
            var base = t.edition(row.baseEditionId);
            check(base.versionLabel.matches("V[1-9][0-9]{0,9}"), "原版编号无效", 409);
            edition.previousEditionId = base.editionId;
            edition.versionLabel = "V" + (LibraryData.number(base.versionLabel.substring(1)) + 1);
        }
        edition.itemId = row.itemId;
        edition.editionId = row.editionId;
        edition.files = row.files;
        item.latestEditionId = row.editionId;
        t.save(edition);
        t.save(item);
    }
}
