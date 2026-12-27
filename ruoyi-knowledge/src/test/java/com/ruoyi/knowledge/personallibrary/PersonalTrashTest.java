package com.ruoyi.knowledge.personallibrary;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.personallibrary.LibraryModels.*;
import com.ruoyi.knowledge.personallibrary.PersonalRetention.Hold;
import com.ruoyi.knowledge.personallibrary.PersonalRetention.Request;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class PersonalTrashTest {
    private final PersonalLibraryRepository db=mock(PersonalLibraryRepository.class);
    private final LibraryTransaction t=new LibraryTransaction(db,"mine",51,null);
    private final Item item=new Item();
    private final Edition old=edition("v1");
    private final Edition latest=edition("v2");
    private final Draft ink=draft("ink");
    private final Draft separate=draft("separate");
    private final Hold hold=new Hold("v1");
    private final List<Edition> versions=new ArrayList<>(List.of(old,latest));

    private static Edition edition(String id) {
        var e=new Edition();
        e.editionId=id; e.itemId="book"; e.rowVersion="1"; e.versionLabel=id;
        e.files=List.of(new Slot("MAIN","shared",null,"sha","1",1,"application/pdf","book",id));
        return e;
    }
    private static Draft draft(String id) {
        var d=new Draft();
        d.draftId=id; d.itemId="book"; d.editionId="v1"; d.contentState="EDITED";
        d.rowVersion="2"; d.headRevision="8";
        return d;
    }
    PersonalTrashTest() {
        item.itemId="book"; item.latestEditionId="v2"; item.lastDraftId="ink"; item.format="PDF";
        item.rowVersion="5";
        separate.trashedAt="earlier"; separate.trashGroup="other";
        hold.rowVersion="1";
        when(db.rows("mine","edition",Edition.class)).thenAnswer(a->new ArrayList<>(versions));
        when(db.rows("mine","item",Item.class)).thenReturn(List.of(item));
        when(db.rows("mine","draft",Draft.class)).thenAnswer(a->new ArrayList<>(List.of(ink,separate)));
        when(db.rows("mine","retention",Hold.class)).thenReturn(List.of(hold));
        when(db.row("mine","item","book",Item.class,true)).thenReturn(item);
        when(db.row("mine","edition","v1",Edition.class,true)).thenReturn(old);
        when(db.row("mine","edition","v2",Edition.class,true)).thenReturn(latest);
    }
    private Request action(String name) {
        var r=new Request();
        r.action=name; r.spaceId="mine"; r.deviceId="ipad"; r.opId="op";
        if (!"EMPTY_TRASH".equals(name)) { r.editionId=old.editionId; r.baseRowVersion=old.rowVersion; }
        if (!"RESTORE".equals(name)) { r.baseSeq=""+t.seq; }
        return r;
    }
    @Test void staleOrAmbiguousSelectionDoesNotWrite() {
        var r=action("TRASH");
        r.baseSeq="50";
        assertThrows(ServiceException.class,()->PersonalRetention.process(t,r));
        r.baseSeq="51"; r.baseRowVersion="2";
        assertThrows(ServiceException.class,()->PersonalRetention.process(t,r));
        r.baseRowVersion="1"; r.editionId="v2";
        assertThrows(ServiceException.class,()->PersonalRetention.process(t,r));
        r.editionId="v1"; latest.retentionState="PURGED";
        assertThrows(ServiceException.class,()->PersonalRetention.process(t,r));
        r.action="EMPTY_TRASH";
        assertThrows(ServiceException.class,()->PersonalRetention.process(t,r));
        r.editionId=null; r.baseRowVersion=null; r.baseSeq=null;
        assertThrows(ServiceException.class,()->PersonalRetention.process(t,r));
        r.baseSeq="52";
        assertThrows(ServiceException.class,()->PersonalRetention.process(t,r));
        assertEquals(51,t.seq);
    }
    @Test void manualRemovalSurvivesPolicyAndCanOnlyRestoreAsOneGroup() {
        var receipt=PersonalRetention.process(t,action("TRASH"));
        assertEquals("v1",receipt.editionId);
        assertNull(item.lastDraftId);
        assertEquals(ink.trashedAt,old.recycledAt);
        assertEquals("other",separate.trashGroup);
        assertTrue(PersonalTrash.manual(LibraryData.read(LibraryData.payload(old),Edition.class)));
        assertThrows(ServiceException.class,()->t.edition("v1"));
        assertThrows(ServiceException.class,()->PersonalRetention.process(t,action("CLAIM")));
        when(db.row("mine","draft","ink",Draft.class,false)).thenReturn(ink);
        var op=new Operation(); op.action="draft.restore"; op.draftId="ink"; op.baseRowVersion=ink.rowVersion;
        assertThrows(ServiceException.class,()->t.operation(op));
        PersonalRetention.reconcile(t,Instant.now().plusSeconds(86400*60));
        assertEquals("RECYCLED",old.retentionState);
        var restore=action("RESTORE");
        assertFalse(LibraryData.JSON.writeValueAsString(restore).contains("baseSeq"));
        PersonalRetention.process(t,restore);
        assertNull(old.retentionState);
        assertNull(ink.trashedAt);
        assertEquals("8",ink.headRevision);
        assertEquals("earlier",separate.trashedAt);
        assertEquals("1",latest.rowVersion);
        assertNotNull(hold.protectedUntil);
    }
    @Test void shelfWithoutPrivateHoldCanBeRemovedAndRestored() {
        old.workId="public"; item.sourceWorkId="public";
        when(db.rows("mine","retention",Hold.class)).thenReturn(List.of());
        PersonalRetention.process(t,action("TRASH"));
        PersonalRetention.reconcile(t,Instant.now());
        assertTrue(PersonalTrash.manual(old));
        PersonalRetention.process(t,action("RESTORE"));
        assertNull(old.retentionState);
        assertNull(ink.trashedAt);
    }
    @Test void neverBreakPublicSourceLinks() {
        latest.files=List.of(new Slot("ANSWER_ONLY",null,"m","sha","1",1,"application/pdf","book","v1"));
        assertThrows(ServiceException.class,()->PersonalRetention.process(t,action("TRASH")));
        assertEquals(51,t.seq);
    }
    @Test void emptyRemovesOnlyTrashedOwnersAndRetainsIndependentCopy() {
        PersonalRetention.process(t,action("TRASH"));
        var a=new AnswerSet(); a.answerSetId="answers"; a.editionId="v1";
        when(db.rows("mine","answerSet",AnswerSet.class)).thenReturn(List.of(a));
        var folder=new Folder(); folder.folderId="gone"; folder.trashedAt="previous";
        when(db.rows("mine","folder",Folder.class)).thenReturn(List.of(folder));
        PersonalRetention.process(t,action("EMPTY_TRASH"));
        verify(db).retire(eq("mine"),eq(folder),anyLong());
        verify(db).retire(eq("mine"),eq(a),anyLong());
        verify(db).retire(eq("mine"),eq(ink),anyLong());
        verify(db).retire(eq("mine"),eq(separate),anyLong());
        verify(db).detach("mine","edition","v1");
        verify(db,never()).detach("mine","edition","v2");
        assertTrue(PersonalRetention.purged(old));
        assertEquals("shared",latest.files.get(0).blobId());
        assertThrows(ServiceException.class,()->PersonalRetention.process(t,action("RESTORE")));
        assertThrows(ServiceException.class,()->t.edition("v1"));
        assertEquals(List.of(latest),t.snapshot(false).editions());
    }
    @Test void discardedItemRetiresAllVersionsIncludingDrafts() {
        item.trashedAt="previous";
        PersonalRetention.process(t,action("EMPTY_TRASH"));
        verify(db).retire(eq("mine"),eq(item),anyLong());
        verify(db).retire(eq("mine"),eq(ink),anyLong());
        verify(db).detach("mine","edition","v1");
        verify(db).detach("mine","edition","v2");
        assertTrue(PersonalRetention.purged(old));
        assertTrue(PersonalRetention.purged(latest));
    }
}
