package com.ruoyi.knowledge.personallibrary;

import static com.ruoyi.knowledge.personallibrary.LibraryData.check;
import static com.ruoyi.knowledge.personallibrary.LibraryData.id;
import static com.ruoyi.knowledge.personallibrary.LibraryData.oneOf;
import static com.ruoyi.knowledge.personallibrary.LibraryData.optional;
import static com.ruoyi.knowledge.personallibrary.LibraryData.text;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.personallibrary.InboxModels.Action;
import com.ruoyi.knowledge.personallibrary.InboxModels.Delivery;
import com.ruoyi.knowledge.personallibrary.InboxModels.Entry;
import com.ruoyi.knowledge.personallibrary.InboxModels.Origin;
import com.ruoyi.knowledge.personallibrary.InboxModels.Part;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Receipt;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Slot;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Snapshot;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

/** All transitions run under the existing space lock, including delivery retry reconciliation. */
final class PersonalInbox {
    private PersonalInbox() {}

    static String key(String resultId) {
        return "in-" + LibraryData.sha(text(resultId, "业务结果号", 256).getBytes(StandardCharsets.UTF_8));
    }

    static Receipt deliver(LibraryTransaction t, PersonalEditions editions, PersonalBlobs blobs, Delivery request) {
        var row = new Entry();
        row.resultId = text(request.resultId, "业务结果号", 256);
        row.deliveryId = key(row.resultId);
        row.workKey = text(request.workKey, "作品标识", 256);
        row.taskId = text(request.taskId, "源任务号", 256);
        row.sourceVersion = text(request.sourceVersion, "来源版本", 128);
        row.channel = oneOf(request.channel, "CODEX", "FEISHU");
        row.channels = List.of(row.channel);
        row.origins = List.of(new Origin(row.channel, row.taskId, request.channelReceipt == null
                ? null : text(request.channelReceipt, "渠道回执", 512)));
        row.suggestedPath = request.suggestedPath == null ? null : text(request.suggestedPath, "建议路径", 512);
        row.mode = oneOf(request.mode, "CREATE", "APPEND", "REPAIR");
        row.title = text(request.title, "标题", 256);
        row.typeCode = LibraryData.type(request.typeCode);
        row.itemId = id(request.itemId);
        row.editionId = id(request.editionId);
        row.baseEditionId = optional(request.baseEditionId);
        row.baseSetId = optional(request.baseSetId);
        row.status = "PENDING";
        var prior = t.db.delivery(t.space, row.deliveryId);
        if (prior != null) { return retry(t, prior, row, request); }
        InboxEditions.verify(t, editions, blobs, row, request);
        t.save(row);
        for (var file : row.files) {
            if (file.blobId() != null) {
                blobs.reference(t.space, file.blobId(), row.kind(), row.deliveryId, PersonalBlobs.purpose(file));
            }
        }
        return row.receipt();
    }

    private static boolean same(Slot stored, String role, Part request) {
        return request != null && role.equals(stored.slot()) && Objects.equals(stored.blobId(), request.blobId())
                && stored.sha256().equals(request.sha256());
    }

    private static boolean sameFiles(List<Slot> files, Delivery request) {
        int count = 1 + (request.answer == null ? 0 : 1) + (request.analysis == null ? 0 : 1)
                + (request.attachments == null ? 0 : request.attachments.size());
        if (files.size() != count || !same(files.get(0), "MAIN", request.main)) { return false; }
        int n = 1;
        if (request.answer != null && !same(files.get(n++), "ANSWER_ONLY", request.answer)) { return false; }
        if (request.analysis != null && !same(files.get(n++), "ANSWER_INLINE", request.analysis)) { return false; }
        int index = 0;
        if (request.attachments != null) {
            for (var part : request.attachments) {
                if (!same(files.get(n++), "ATTACHMENT_" + (++index), part)) { return false; }
            }
        }
        return true;
    }

    private static Receipt retry(LibraryTransaction t, Entry prior, Entry row, Delivery request) {
        check(prior.resultId.equals(row.resultId) && prior.workKey.equals(row.workKey)
                && prior.mode.equals(row.mode) && prior.sourceVersion.equals(row.sourceVersion)
                && prior.itemId.equals(row.itemId) && prior.editionId.equals(row.editionId)
                && Objects.equals(prior.baseEditionId, row.baseEditionId)
                && Objects.equals(prior.baseSetId, row.baseSetId) && sameFiles(prior.files, request),
                "该结果号已用于其他内容，请核对原交付", 409);
        if (!prior.channels.contains(row.channel)) {
            var origins = new ArrayList<>(prior.origins);
            origins.addAll(row.origins);
            prior.origins = List.copyOf(origins);
            prior.channels = origins.stream().map(Origin::channel).toList();
            t.save(prior);
        }
        return prior.receipt();
    }

    static Receipt action(LibraryTransaction t, PersonalEditions editions, PersonalBlobs blobs,
                          String deliveryId, Action action) {
        var row = t.db.row(t.space, "inbox", id(deliveryId), Entry.class, true);
        String name = oneOf(action.action, "SAVE", "READ", "IGNORE", "RESTORE");
        if (("SAVE".equals(name) && "SAVED".equals(row.status)) || ("READ".equals(name) && row.read)) {
            return row.receipt();
        }
        check(row.rowVersion.equals(action.baseRowVersion), "收件状态已变更，请刷新", 409);
        check(!"SAVED".equals(row.status), "已保存的资料请在个人目录处理", 409);
        check("SAVE".equals(name) || action.folderId == null, "此操作不能指定目录", 400);
        switch (name) {
            case "READ" -> row.read = true;
            case "IGNORE" -> {
                check("PENDING".equals(row.status), "该收件已忽略", 409);
                row.status = "IGNORED";
            }
            case "RESTORE" -> {
                check("IGNORED".equals(row.status), "只能找回已忽略的收件", 409);
                row.status = "PENDING";
            }
            case "SAVE" -> {
                check("PENDING".equals(row.status), "请先找回已忽略的收件", 409);
                InboxEditions.save(t, editions, blobs, row, optional(action.folderId));
                row.read = true;
                row.status = "SAVED";
                PersonalRetention.reconcile(t, java.time.Instant.now());
            }
            default -> throw new ServiceException("不支持的收件操作", 400);
        }
        t.save(row);
        return row.receipt();
    }

    static PersonalLibraryService.FileStream file(LibraryTransaction t, PersonalEditions editions,
                                                  PersonalBlobs blobs, String deliveryId, String slot) {
        var row = t.db.row(t.space, "inbox", id(deliveryId), Entry.class, true);
        var part = row.files.stream().filter(f -> f.slot().equals(slot)).findFirst()
                .orElseThrow(() -> new ServiceException("未找到该交付文件", 404));
        if ("SAVED".equals(row.status) || part.blobId() == null) {
            var version = t.edition(row.editionId);
            check(row.itemId.equals(version.itemId) && version.files.stream().anyMatch(f ->
                    slot.equals(f.slot()) && Objects.equals(part.blobId(), f.blobId())
                            && Objects.equals(part.memberId(),f.memberId()) && part.sha256().equals(f.sha256())),
                    "交付部件已替换，请从我的资料打开", 409);
            var owned = editions.download(t, row.editionId, slot);
            check(part.sha256().equals(owned.sha256()), "此配套已替换，请从我的资料打开", 409);
            return owned;
        }
        return blobs.inbox(t.space, row.deliveryId, part);
    }

    static Snapshot project(Snapshot data, int protocol) {
        check(protocol == 0 || protocol == 1, "收件协议版本无效", 400);
        if (protocol == 1) { return data; }
        var hidden = data.items().stream().filter(i -> "FILE".equals(i.format))
                .map(i -> i.itemId).collect(Collectors.toSet());
        var visible = data.editions().stream().filter(e -> !hidden.contains(e.itemId)).map(e -> {
            if (e.files == null || e.files.stream().noneMatch(f -> f.slot().startsWith("ATTACHMENT_"))) {
                return e;
            }
            var copy = LibraryData.read(LibraryData.payload(e), LibraryModels.Edition.class);
            copy.files = e.files.stream().filter(f -> !f.slot().startsWith("ATTACHMENT_")).toList();
            return copy;
        }).toList();
        return new Snapshot(data.spaceId(),data.snapshotSeq(),data.seq(),data.nextPageToken(),data.folders(),
                data.items().stream().filter(i -> !hidden.contains(i.itemId)).toList(),visible,
                data.drafts().stream().filter(d -> !hidden.contains(d.itemId)).toList());
    }
}
