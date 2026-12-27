package com.ruoyi.knowledge.personallibrary;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import com.ruoyi.knowledge.storage.KbStorageProperties;
import com.ruoyi.knowledge.storage.ObjectStorage;
import com.ruoyi.knowledge.personallibrary.PersonalExpiryRepository.Pending;
import com.ruoyi.knowledge.personallibrary.PersonalBlobs.Piece;
import static org.mockito.Mockito.when;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Draft;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Edition;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Item;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Row;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Slot;
import com.ruoyi.knowledge.personallibrary.PersonalRetention.Hold;
import com.ruoyi.knowledge.personallibrary.PersonalRetention.Request;
import com.ruoyi.knowledge.personallibrary.RetentionPolicy.Decision;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PersonalRetentionTest {
    private static final Instant NOW = Instant.parse("2026-12-27T01:00:00Z");
    private final Item item = item("book", "6");
    private final Map<String, Item> items = new HashMap<>(Map.of("book",item));
    private final List<Edition> versions = new ArrayList<>();
    private final List<Draft> drafts = new ArrayList<>();
    private final Map<String,Hold> holds = new HashMap<>();

    private static Item item(String key,String latest) {
        var i = new Item();
        i.itemId=key; i.latestEditionId=latest; i.format="PDF"; i.source="CODEX";
        return i;
    }
    private static Slot file(String role,String blob,String size,String edition) {
        return new Slot(role,blob,null,"sha-"+blob,size,null,"application/pdf","book",edition);
    }

    PersonalRetentionTest() {
        for (int n=1;n<=6;n++) {
            String key=""+n;
            var e = new Edition();
            e.itemId="book"; e.editionId=key; e.versionLabel="V"+key; e.rowVersion="1";
            e.files=List.of(file("MAIN","main-"+key,"100",key),file("ANSWER_ONLY","answers","5",key),
                    file("ANSWER_INLINE","analysis","80",key));
            versions.add(e);
            holds.put(key,new Hold(key));
        }
        edit(2,"EDITED"); edit(6,"EDITED");
    }
    private Draft edit(int version,String state) {
        var d=new Draft(); d.itemId="book"; d.editionId=""+version;
        d.draftId="draft-"+version+"-"+drafts.size(); d.headRevision="2"; d.contentState=state;
        drafts.add(d); return d;
    }
    private List<Decision> assess() { return RetentionPolicy.evaluate(items,versions,drafts,holds,NOW); }
    private List<String> discarded() {
        return assess().stream().filter(d->"RECYCLE".equals(d.reason())).map(d->d.edition().editionId).toList();
    }

    @Test void allWrittenPlusTwoNewestConfirmedBlank() {
        assertEquals(List.of("3","1"),discarded());
        assertEquals(200L,RetentionPolicy.reclaimable(assess(),"book"));
        drafts.clear();
        assertEquals(List.of("4","3","2","1"),discarded());
        for(int i=1;i<=6;i++) {edit(i,"EDITED");}
        assertTrue(discarded().isEmpty());
    }

    @Test void copySharesBytesButDoesNotKeepVersionInList() {
        var copy = new Edition();
        copy.editionId="copy-1"; copy.itemId="copy"; copy.versionLabel="V1";
        copy.files=versions.get(0).files.stream().map(s->s.as(s.slot(),"copy","copy-1")).toList();
        versions.add(copy); items.put("copy",item("copy","copy-1"));
        holds.put("copy-1",new Hold("copy-1"));
        assertEquals(List.of("3","1"),discarded());
        assertEquals(100L,RetentionPolicy.reclaimable(assess(),"book"));
        copy.files=List.of(file("ANSWER_ONLY","main-1","100","1"));
        assertEquals(List.of("3"),discarded());
    }

    @Test void missingDeviceLegacyConflictAndResumeCannotBeCleared() {
        holds.get("3").devices.add("offline");
        assertEquals(List.of("1"),discarded());
        holds.get("4").devices.add("also-offline");
        assertTrue(discarded().isEmpty());
        holds.get("4").devices.clear();
        var empty=edit(1,"EMPTY");
        item.lastDraftId=empty.draftId;
        assertTrue(discarded().isEmpty());
        item.lastDraftId=null;
        assertEquals(List.of("1"),discarded());
        empty.conflict=true;
        assertTrue(discarded().isEmpty());
        empty.conflict=false;
        holds.remove("1");
        assertTrue(discarded().isEmpty());
        holds.get("3").legacy=true;
        holds.get("3").devices.clear();
        assertTrue(discarded().isEmpty());
    }

    @Test void browserInitializationEraserAndIntentionallyClearedAreDifferent() {
        Draft d=new Draft(); d.headRevision="0";
        assertEquals("EMPTY",RetentionPolicy.state(d,"EMPTY",false));
        d.headRevision="1";
        assertEquals("UNKNOWN",RetentionPolicy.state(d,"EMPTY",false));
        d.contentState="EDITED";
        assertEquals("EDITED",RetentionPolicy.state(d,"EMPTY",false));
        assertEquals("EDITED",RetentionPolicy.state(d,"CLEARED",true));
        assertEquals("CLEARED",RetentionPolicy.state(d,"CLEARED",false));
    }

    private LibraryTransaction transaction() {
        var db = mock(PersonalLibraryRepository.class);
        when(db.rows("s","item",Item.class)).thenReturn(List.of(item));
        when(db.rows("s","draft",Draft.class)).thenReturn(drafts);
        when(db.rows("s","edition",Edition.class)).thenAnswer(a->new ArrayList<>(versions));
        when(db.rows("s","retention",Hold.class)).thenAnswer(a->new ArrayList<>(holds.values()));
        when(db.row("s","item","book",Item.class,true)).thenReturn(item);
        when(db.row(eq("s"),eq("edition"),any(),eq(Edition.class),eq(true)))
                .thenAnswer(a->versions.stream().filter(e->e.editionId.equals(a.getArgument(2))).findFirst().orElseThrow());
        doAnswer(a->{Row row=a.getArgument(1);assertTrue(LibraryData.payload(row).contains("rowVersion"));return null;})
                .when(db).save(eq("s"),any(),anyLong(),anyLong());
        return new LibraryTransaction(db,"s",0,null);
    }

    @Test void onlyLastAckStartsClockAndStaleAcksAreRejected() {
        var t=transaction(); Hold h=holds.get("1");
        h.devices.addAll(List.of("ipad","other"));
        PersonalRetention.reconcile(t,NOW);
        var e=versions.get(0);
        assertEquals("CANDIDATE",e.retentionState);
        assertNull(e.recycledAt);
        PersonalRetention.decorate(t,versions,"ipad");
        assertTrue(e.needsAck);
        var r=new Request();r.deviceId="ipad";r.action="ACK";r.editionId="1";r.baseRowVersion=e.rowVersion;
        PersonalRetention.process(t,r);
        assertNull(e.recycledAt);
        r.deviceId="other";
        assertThrows(ServiceException.class,()->PersonalRetention.process(t,r));
        r.baseRowVersion=e.rowVersion;
        PersonalRetention.process(t,r);
        assertEquals("RECYCLED",e.retentionState);
        var then=Instant.parse(e.recycledAt);
        Decision d=assess().stream().filter(a->"1".equals(a.edition().editionId)).findFirst().orElseThrow();
        assertFalse(d.expired(then.plus(Duration.ofDays(30)).minusMillis(1)));
        assertTrue(d.expired(then.plus(Duration.ofDays(30))));
        e.answerSetId="changed";
        assertFalse(assess().stream().anyMatch(a->a.edition()==e && a.expired(then.plus(Duration.ofDays(31)))));
        r.action="RESTORE";r.baseRowVersion=e.rowVersion;
        PersonalRetention.process(t,r);
        assertNull(e.retentionState);
        assertTrue(Instant.parse(h.protectedUntil).isAfter(then));
    }

    @Test void expiryChecksAgainAndKeepsIdentifiersOutOfManifest() {
        var t=transaction();
        var expiry=mock(PersonalExpiryRepository.class);
        PersonalRetention.reconcile(t,NOW);
        PersonalRetentionWorker.prepare(t,NOW.plus(Duration.ofDays(29)),expiry);
        verify(expiry,never()).release(any(),any());
        edit(3,"EDITED");
        PersonalRetentionWorker.prepare(t,NOW.plus(Duration.ofDays(30)),expiry);
        verify(expiry,times(1)).release("s","1");
        verify(expiry,never()).release("s","3");
        var retired=versions.get(0);
        assertTrue(PersonalRetention.purged(retired));
        assertEquals("V1",retired.versionLabel);
        assertEquals("sha-main-1",retired.files.get(0).sha256());
        assertNull(retired.files.get(0).blobId());
        assertNull(versions.get(2).retentionState);
        assertThrows(ServiceException.class,()->t.edition("1"));
        var snapshot=t.snapshot(false);
        assertFalse(snapshot.editions().stream().anyMatch(PersonalRetention::purged));
        assertEquals(1,LibraryData.JSON.valueToTree(snapshot).path("retentionProtocol").asInt());
    }

    @Test void objectRemovalRequiresExactPrivateVersionAndVerifiedAbsence() {
        String hash="d".repeat(64);
        String key="knowledge-library/personal/s/private/0-"+hash;
        var storage=new KbStorageProperties();storage.setBucket("bucket");
        var objects=mock(ObjectStorage.class);
        var job=new Pending("s","private","bucket",100);
        var p=new Piece(0,hash,key,"v1");
        var stored=new ObjectStorage.StoredObject("v1",100,hash);
        var wrong=new ObjectStorage.StoredObject("v2",100,hash);
        when(objects.stat("bucket",key)).thenReturn(wrong,stored,stored,stored,null,null);
        assertThrows(ServiceException.class,()->PersonalRetentionWorker.erase(objects,storage,job,
                List.of(new Piece(0,hash,"public/file","v1"))));
        assertThrows(ServiceException.class,()->PersonalRetentionWorker.erase(objects,storage,job,List.of(p)));
        verify(objects,never()).delete(any(),any(),any());
        assertThrows(ServiceException.class,()->PersonalRetentionWorker.erase(objects,storage,job,List.of(p)));
        PersonalRetentionWorker.erase(objects,storage,job,List.of(p));
        PersonalRetentionWorker.erase(objects,storage,job,List.of(p));
        verify(objects,times(2)).delete("bucket",key,"v1");
    }

    @Test void newInkAndDownloadRebalanceWithoutChurningTheRestorationWindow() {
        var t=transaction();
        drafts.clear();
        PersonalRetention.reconcile(t,NOW);
        assertEquals("RECYCLED",versions.get(3).retentionState);
        edit(2,"EDITED"); edit(6,"EDITED");
        PersonalRetention.reconcile(t,NOW);
        assertNull(versions.get(3).retentionState);
        assertNull(holds.get("4").protectedUntil);
        holds.get("3").devices.add("ipad-b");
        for(int i=0;i<4;i++) { PersonalRetention.reconcile(t,NOW); }
        assertEquals("RECYCLED",versions.get(0).retentionState);
        assertEquals("CANDIDATE",versions.get(2).retentionState);
        holds.get("5").devices.add("ipad-a");
        PersonalRetention.reconcile(t,NOW);
        assertNull(versions.get(4).retentionState);
        assertNull(versions.get(2).retentionState);
        assertNull(holds.get("1").protectedUntil);
    }

    @Test void repeatedDownloadInvalidatesAnInFlightAckEvenFromSameDevice() {
        var t=transaction();
        holds.get("1").devices.add("ipad");
        PersonalRetention.reconcile(t,NOW);
        var r=new Request();r.deviceId="ipad";r.action="ACK";r.editionId="1";r.baseRowVersion=versions.get(0).rowVersion;
        PersonalRetention.downloaded(t,"1",null,"ipad");
        assertThrows(ServiceException.class,()->PersonalRetention.process(t,r));
        assertTrue(holds.get("1").devices.contains("ipad"));
    }

    @Test void delayedInkRestoresSameIdAndRestartsProtection() {
        var t=transaction();
        PersonalRetention.reconcile(t,NOW);
        var e=versions.get(2);
        assertEquals("RECYCLED",e.retentionState);
        edit(3,"EDITED");
        PersonalRetention.reconcile(t,NOW.plus(Duration.ofDays(3)));
        assertNull(e.retentionState);
        assertEquals("3",e.editionId);
        assertEquals(List.of("1"),discarded());
        String saved=LibraryData.payload(holds.get("3"));
        assertEquals(NOW.plus(Duration.ofDays(33)).toString(),LibraryData.read(saved,Hold.class).protectedUntil);
    }
}
