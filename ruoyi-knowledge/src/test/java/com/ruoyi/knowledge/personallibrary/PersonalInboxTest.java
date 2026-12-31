package com.ruoyi.knowledge.personallibrary;

import static com.ruoyi.knowledge.personallibrary.InboxTestSpace.SPACE;
import static com.ruoyi.knowledge.personallibrary.LibraryData.JSON;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.SecurityUtils;
import com.ruoyi.knowledge.personallibrary.InboxModels.Action;
import com.ruoyi.knowledge.personallibrary.InboxModels.Delivery;
import com.ruoyi.knowledge.personallibrary.InboxModels.Entry;
import com.ruoyi.knowledge.personallibrary.InboxModels.Part;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Draft;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Receipt;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PersonalInboxTest {
    private final InboxTestSpace db = new InboxTestSpace();
    private final PersonalBlobs blobs = mock(PersonalBlobs.class);
    private final PersonalEditions editions = new PersonalEditions(null, blobs);
    private final PersonalLibraryService service = new PersonalLibraryService(db, null, blobs, editions);
    private final LibraryTransaction tx = db.open(7, SPACE, true);
    private Delivery first;

    private void upload(Part part, boolean pdf) {
        var size = switch (part.fileName()) {
            case "练习.pdf" -> 20;
            case "answer.pdf" -> 21;
            case "analysis.pdf" -> 23;
            case "notes.txt" -> 4;
            default -> 321;
        };
        var file = new PersonalBlobs.Upload(part.blobId(), pdf ? "PDF" : "ASSET", part.sha256(), size,
                pdf ? "application/pdf" : "text/plain", "isolated", true);
        when(blobs.get(SPACE, part.blobId())).thenReturn(file);
        when(blobs.require(SPACE, part.blobId(), file.purpose())).thenReturn(file);
    }

    @BeforeEach void fixture() throws IOException {
        try (var stream = getClass().getResourceAsStream("/personallibrary/wire.json")) {
            first = JSON.readValue(stream, Delivery.class);
        }
        upload(first.main, true);
        upload(first.answer, true);
        upload(first.analysis, true);
        upload(first.attachments.get(0), false);
    }

    private Receipt deliver(Delivery request) { return PersonalInbox.deliver(tx, editions, blobs, request); }
    private Entry row(Receipt receipt) { return db.delivery(SPACE, receipt.deliveryId); }
    private Action action(String name, Receipt receipt, String folder) {
        var act = new Action();
        act.spaceId = SPACE;
        act.opId = LibraryData.uuid();
        act.deviceId = "ipad-test";
        act.action = name;
        act.baseRowVersion = receipt.rowVersion;
        act.folderId = folder;
        return act;
    }
    private Receipt apply(String name, Receipt receipt) {
        return PersonalInbox.action(tx, editions, blobs, receipt.deliveryId, action(name, receipt, null));
    }

    private Delivery revision(boolean append, Receipt receipt) {
        var request = JSON.readValue(JSON.writeValueAsString(first), Delivery.class);
        request.mode = append ? "APPEND" : "REPAIR";
        request.resultId = append ? "version-2" : "repair-1";
        request.sourceVersion = append ? "V2" : "V1.1";
        request.baseEditionId = first.editionId;
        request.answer = null;
        request.attachments = null;
        if (append) {
            request.editionId = "v2";
            request.main = new Part("new","b".repeat(64),"新版.pdf");
            request.analysis = null;
            upload(request.main, true);
        } else {
            request.setBaseSetId(receipt.answerSetId);
            request.analysis = new Part("replacement","f".repeat(64),"解析.pdf");
            upload(request.analysis, true);
        }
        return request;
    }

    @Test void realPythonWireStaysInvisibleAndPinnedUntilSaved() {
        var pending = deliver(first);
        var row = row(pending);
        assertEquals("PENDING", row.status);
        assertEquals(List.of("MAIN","ANSWER_ONLY","ANSWER_INLINE","ATTACHMENT_1"),
                row.files.stream().map(LibraryModels.Slot::slot).toList());
        assertEquals("notes.txt", row.files.get(3).fileName());
        assertEquals("4", row.files.get(3).size());
        assertTrue(tx.snapshot(false).items().isEmpty());
        assertTrue(tx.snapshot(false).editions().isEmpty());
        verify(blobs, times(3)).reference(eq(SPACE),any(),eq("inbox"),eq(row.deliveryId),eq("PDF"));
        verify(blobs).reference(SPACE,first.attachments.get(0).blobId(),"inbox",row.deliveryId,"ASSET");
        PersonalInbox.file(tx, editions, blobs, pending.deliveryId, "MAIN");
        verify(blobs).inbox(SPACE,pending.deliveryId,row.files.get(0));
        assertThrows(ServiceException.class, () -> PersonalInbox.file(tx, editions, blobs, pending.deliveryId, "BODY"));
        var read = apply("READ",pending);
        assertTrue(row(read).read);
        assertEquals("PENDING", read.status);
        assertTrue(tx.items().isEmpty());
        var ignored = apply("IGNORE", read);
        assertThrows(ServiceException.class, () -> apply("SAVE", ignored));
        assertThrows(ServiceException.class, () -> apply("RESTORE", read));
        verify(blobs,never()).releaseDelivery(any(),any());
        var restored = apply("RESTORE",ignored);
        assertThrows(ServiceException.class, () -> PersonalInbox.action(tx, editions, blobs,
                restored.deliveryId, action("SAVE", restored, "missing")));
        assertTrue(tx.items().isEmpty());
        var saved = apply("SAVE",restored);
        assertEquals("SAVED", saved.status);
        assertEquals(pending.answerSetId, saved.answerSetId);
        assertEquals(saved.answerSetId,tx.edition(first.editionId).answerSetId);
        assertEquals(4,tx.edition(first.editionId).files.size());
        assertEquals(3,PersonalInbox.project(tx.snapshot(false),0).editions().get(0).files.size());
        assertEquals(4,PersonalInbox.project(tx.snapshot(false),1).editions().get(0).files.size());
        verify(blobs).releaseDelivery(SPACE,row.deliveryId);
    }

    @Test void twoChannelsShareOneDeliveryButCannotSubstituteBytes() {
        var pending = deliver(first);
        first.channel = "FEISHU";
        first.channelReceipt = "reply";
        first.taskId = "task-2";
        var other = deliver(first);
        assertEquals(pending.deliveryId, other.deliveryId);
        assertEquals(List.of("CODEX","FEISHU"),row(other).channels);
        assertEquals("reply",row(other).origins.get(1).channelReceipt());
        assertEquals(other.rowVersion,deliver(first).rowVersion);
        assertEquals(1, db.rows(SPACE,"inbox",Entry.class).size());
        apply("SAVE",other);
        assertEquals("SAVED",deliver(first).status);
        first.main = first.answer;
        assertThrows(ServiceException.class, () -> deliver(first));
        assertEquals(1,tx.items().size());
    }

    @Test void pendingNextEditionDoesNotChangeHandwritingFolderOrCompanions() {
        var pending = deliver(first);
        var next = deliver(revision(true,pending));
        assertThrows(ServiceException.class, () -> apply("SAVE",next));
        assertTrue(tx.items().isEmpty());
        tx.createFolder("math",null,"数学",null);
        var v1 = PersonalInbox.action(tx,editions,blobs,pending.deliveryId,action("SAVE",pending,"math"));
        var draft = new Draft();
        draft.itemId = first.itemId;
        draft.draftId = "ink";
        draft.editionId = first.editionId;
        draft.contentState = "EDITED";
        draft.headRevision = "8";
        tx.save(draft);
        var item = tx.item(first.itemId);
        item.lastDraftId = draft.draftId;
        tx.save(item);
        String original = LibraryData.payload(tx.edition(first.editionId));
        var ignored = apply("IGNORE", next);
        assertEquals(original, LibraryData.payload(tx.edition(first.editionId)));
        assertEquals(first.editionId,tx.item(first.itemId).latestEditionId);
        assertEquals("math",tx.item(first.itemId).folderId);
        var accepted = apply("SAVE",apply("RESTORE",ignored));
        assertEquals("math", accepted.folderId);
        assertEquals("v2",tx.item(first.itemId).latestEditionId);
        assertEquals("ink",tx.item(first.itemId).lastDraftId);
        assertEquals("8",tx.draft("ink").headRevision);
        assertEquals(first.editionId, tx.edition("v2").previousEditionId);
        assertEquals(v1.answerSetId,tx.edition(first.editionId).answerSetId);
        assertEquals(1,tx.edition("v2").files.size());
        assertEquals(2,tx.editions().size());
    }

    @Test void pendingRepairBindsThePreallocatedSetAndReplacesOnlyOneSlot() {
        var pending = deliver(first);
        var repair = deliver(revision(false,pending));
        assertEquals(2,row(repair).files.size());
        var v1 = apply("SAVE",pending);
        var prior = tx.edition(first.editionId);
        var stale = revision(false, v1);
        stale.resultId = "different-result";
        var rival = deliver(stale);
        var saved = apply("SAVE",repair);
        var current = tx.edition(first.editionId);
        assertEquals(saved.answerSetId,current.answerSetId);
        assertNotEquals(prior.answerSetId,current.answerSetId);
        assertEquals(prior.files.get(0),current.files.get(0));
        assertEquals(prior.files.get(1),current.files.get(1));
        assertEquals("replacement",current.files.get(2).blobId());
        assertEquals(prior.files.get(3),current.files.get(3));
        assertThrows(ServiceException.class, () ->
                PersonalInbox.file(tx, editions, blobs, v1.deliveryId, "ANSWER_INLINE"));
        verify(blobs,never()).download(any(),any());
        assertThrows(ServiceException.class, () -> apply("SAVE",rival));
        assertEquals("PENDING",row(rival).status);
        assertEquals(1,tx.editions().size());
    }

    @Test void rejectWrongBaseIncompleteBytesAndStaleUpdate() {
        first.main = new Part(first.main.blobId(),"d".repeat(64),"bad.pdf");
        assertThrows(ServiceException.class, () -> deliver(first));
        assertEquals(0,tx.seq);
        first.main = new Part(first.main.blobId(),blobs.get(SPACE,first.main.blobId()).hash(),"main.pdf");
        var saved = apply("SAVE",deliver(first));
        var repair = revision(false,saved);
        repair.setPresent = false;
        assertThrows(ServiceException.class, () -> deliver(repair));
        repair.setBaseSetId(saved.answerSetId);
        repair.main = first.answer;
        assertThrows(ServiceException.class, () -> deliver(repair));
        var candidate = deliver(revision(false,saved));
        var next = deliver(revision(true,saved));
        apply("SAVE",next);
        assertThrows(ServiceException.class, () -> apply("SAVE",candidate));
        assertEquals("PENDING",row(candidate).status);
        assertEquals("v2",tx.item(first.itemId).latestEditionId);
    }

    @Test void trashDoesNotReviveFromSavedReplayOrPendingRevision() {
        var received = deliver(first);
        var saved = apply("SAVE",received);
        var revision = deliver(revision(true,saved));
        var owner = tx.item(first.itemId);
        owner.trashedAt = "2026-12-31T01:00:00Z";
        tx.save(owner);
        assertThrows(ServiceException.class, () -> apply("SAVE", revision));
        assertEquals("PENDING",row(revision).status);
        assertEquals("SAVED",apply("SAVE",received).status);
        assertThrows(ServiceException.class, () -> tx.item(first.itemId));
        assertThrows(ServiceException.class, () -> PersonalInbox.file(tx, editions, blobs, saved.deliveryId, "MAIN"));
    }

    @Test void documentAvailableOnlyToOptedInClients() {
        first.main = first.attachments.get(0);
        first.answer = null;
        first.analysis = null;
        first.attachments = List.of();
        var saved = apply("SAVE",deliver(first));
        assertEquals("FILE",tx.item(saved.itemId).format);
        assertNull(saved.answerSetId);
        assertTrue(PersonalInbox.project(tx.snapshot(false),0).items().isEmpty());
        assertTrue(PersonalInbox.project(tx.snapshot(false),0).editions().isEmpty());
        var visible = PersonalInbox.project(tx.snapshot(false),1);
        var doc = visible.editions().get(0).files.get(0);
        assertEquals("text/plain",doc.mimeType());
        assertEquals("notes.txt",doc.fileName());
        editions.download(tx,saved.editionId,"MAIN");
        verify(blobs).require(SPACE,doc.blobId(),"ASSET");
        var update = revision(true,saved);
        update.main = new Part("text2","c".repeat(64),"v2.txt");
        upload(update.main,false);
        apply("SAVE",deliver(update));
        assertEquals("V2",tx.edition(update.editionId).versionLabel);
    }

    @Test void replayAndReadAreScopedToTheLoggedInOwner() {
        try (var identity = mockStatic(SecurityUtils.class)) {
            identity.when(SecurityUtils::getUserId).thenReturn(7L);
            var pending = service.transact("inbox",null,first);
            assertEquals(1,db.seq);
            assertEquals(pending.deliveryId,service.transact("inbox",null,first).deliveryId);
            var save = action("SAVE",pending,null);
            service.transact("inbox/actions",pending.deliveryId,save);
            long seq = db.seq;
            assertEquals("SAVED",service.transact("inbox",null,first).status);
            assertEquals("SAVED",service.transact("inbox/actions",pending.deliveryId,save).status);
            assertEquals(seq,db.seq);
            first.workKey = "changed";
            assertThrows(ServiceException.class, () -> service.transact("inbox",null,first));
            identity.when(SecurityUtils::getUserId).thenReturn(8L);
            assertThrows(ServiceException.class, () -> service.transact("inbox",null,first));
            assertThrows(ServiceException.class, () -> service.inbox(SPACE,1,50,null,null));
            assertThrows(ServiceException.class, () -> service.inboxFile(SPACE,pending.deliveryId,"MAIN"));
            assertThrows(ServiceException.class, () -> service.transact("inbox/actions",pending.deliveryId,save));
        }
    }

    @Test void legacyCompanionUpdateAlsoPreservesNewAttachments() {
        var v1 = apply("SAVE",deliver(first));
        var old = tx.edition(v1.editionId);
        var update = new PersonalBundles.Bundle();
        update.itemId = v1.itemId;
        update.editionId = update.baseEditionId = v1.editionId;
        update.baseSetId = v1.answerSetId;
        update.mode = "REPAIR";
        update.main = new PersonalBundles.Part(first.main.blobId(), first.main.sha256());
        update.answer = new PersonalBundles.Part(first.answer.blobId(), first.answer.sha256());
        var replacement = revision(false,v1).analysis;
        update.analysis = new PersonalBundles.Part(replacement.blobId(),replacement.sha256());
        PersonalBundles.publish(editions, blobs, tx, update);
        var after = tx.edition(v1.editionId);
        assertEquals(old.files.get(3),after.files.get(3));
        assertEquals("replacement",after.files.get(2).blobId());
        assertEquals("练习.pdf",after.files.get(0).fileName());
    }

    @Test void publicMainRetainsMemberAndRequiresLivePermissionEvenBeforeAdoption() {
        var publicSource = mock(PersonalSources.class);
        var book = new PersonalEditions(publicSource, blobs);
        var item = new LibraryModels.Item();
        item.itemId = first.itemId;
        item.latestEditionId = first.editionId;
        item.format = "PDF";
        item.source = "PRODUCT";
        item.sourceWorkId = "shelf-work";
        tx.save(item);
        var edition = new LibraryModels.Edition();
        edition.itemId = item.itemId;
        edition.editionId = first.editionId;
        edition.workId = item.sourceWorkId;
        edition.workVersionId = "book-1";
        var main = new LibraryModels.Slot("MAIN",null,"member-1",first.main.sha256(),"20",1,
                "application/pdf",item.itemId,edition.editionId);
        edition.files = List.of(main);
        tx.save(edition);
        var repair = revision(false, new Receipt());
        repair.main = new Part(null, first.main.sha256(), "原件.pdf");
        var stream = new PersonalLibraryService.FileStream("application/pdf",20,main.sha256(),s -> {});
        when(publicSource.download(any(),eq(main))).thenReturn(stream);
        var pending = PersonalInbox.deliver(tx, book, blobs, repair);
        assertEquals("member-1",row(pending).files.get(0).memberId());
        verify(blobs,times(1)).reference(eq(SPACE),eq("replacement"),eq("inbox"),any(),eq("PDF"));
        assertSame(stream, PersonalInbox.file(tx,book,blobs,pending.deliveryId,"MAIN"));
        when(publicSource.download(any(),eq(main))).thenThrow(new ServiceException("撤权",403));
        assertThrows(ServiceException.class, () -> PersonalInbox.file(tx,book,blobs,pending.deliveryId,"MAIN"));
        assertThrows(ServiceException.class, () -> PersonalInbox.action(tx,book,blobs,pending.deliveryId,
                action("SAVE",pending,null)));
        assertEquals("PENDING",row(pending).status);
        doReturn(stream).when(publicSource).download(any(),eq(main));
        PersonalInbox.action(tx,book,blobs,pending.deliveryId, action("SAVE",pending,null));
        assertEquals(main,tx.edition(edition.editionId).files.get(0));
        assertSame(stream, PersonalInbox.file(tx,book,blobs,pending.deliveryId,"MAIN"));
        assertEquals("replacement",tx.edition(edition.editionId).files.get(1).blobId());
        assertEquals("PRODUCT",tx.item(first.itemId).source);
    }

    @Test void exportSyntheticResponseFixture() throws Exception {
        try (var identity = mockStatic(SecurityUtils.class)) {
            identity.when(SecurityUtils::getUserId).thenReturn(7L);
            var v1 = service.transact("inbox",null,first);
            var second = JSON.readValue(JSON.writeValueAsString(first), Delivery.class);
            second.main = first.attachments.get(0);
            second.title = "反馈";
            second.answer = null;
            second.analysis = null;
            second.attachments = List.of();
            second.workKey = second.itemId = "notes-85";
            second.editionId = "notes-v1-85";
            second.resultId = "notes-result-85";
            second.opId = "notes-send-85";
            var doc = service.transact("inbox",null,second);
            var cases = new java.util.LinkedHashMap<String,Object>();
            cases.put("deliver", v1);
            cases.put("inbox", new InboxModels.Page(SPACE,List.of(row(doc), row(v1)),2,1,50));
            cases.put("save", service.transact("inbox/actions",v1.deliveryId,action("SAVE",v1,null)));
            cases.put("fileSave", service.transact("inbox/actions",doc.deliveryId,action("SAVE",doc,null)));
            cases.put("saved", new InboxModels.Page(SPACE,List.of(row(doc),row(v1)),2,1,50));
            cases.put("manifest", service.manifest(SPACE,"ipad-test",false,1));
            cases.put("legacy", service.manifest(SPACE,"ipad-test",false,0));
            cases.replaceAll((key,value) -> com.ruoyi.common.core.domain.AjaxResult.success(value));
            var output = JSON.writerWithDefaultPrettyPrinter().writeValueAsString(cases);
            assertEquals("FILE", JSON.readTree(output).at("/manifest/data/items").valueStream()
                    .filter(i -> "notes-85".equals(i.path("itemId").asString())).findFirst().orElseThrow()
                    .path("format").asString());
            java.nio.file.Files.writeString(java.nio.file.Path.of("target","inbox-wire85.json"),output);
        }
    }

    @Test void racingDevicesReceiveOneActualFolderUnderSimulatedOwnerLock() throws Exception {
        tx.createFolder("a",null,"甲",null);
        tx.createFolder("b",null,"乙",null);
        var pending = deliver(first);
        var ready = new CountDownLatch(2);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var calls = List.of("a","b").stream().map(folder -> executor.submit(() -> {
                var save = action("SAVE",pending,folder);
                save.deviceId = folder;
                ready.countDown();
                assertTrue(ready.await(5,TimeUnit.SECONDS));
                synchronized (db) {
                    return PersonalInbox.action(tx,editions,blobs,pending.deliveryId,save);
                }
            })).toList();
            var one = calls.get(0).get(8,TimeUnit.SECONDS);
            var two = calls.get(1).get(8,TimeUnit.SECONDS);
            assertEquals(one.folderId,two.folderId);
            assertEquals(one.folderId,tx.item(first.itemId).folderId);
            assertEquals(1,tx.items().size());
            assertEquals(1,tx.editions().size());
            verify(blobs,times(1)).releaseDelivery(SPACE,pending.deliveryId);
        } finally {
            executor.shutdownNow();
        }
    }
}
