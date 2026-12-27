package com.ruoyi.knowledge.personallibrary;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.personallibrary.LibraryModels.*;
import com.ruoyi.knowledge.personallibrary.PersonalBundles.Bundle;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PersonalBundlesTest {
    private final String childKey="cx-"+LibraryData.sha(String.join("\0","answer-document","space","work","ANSWER_ONLY")
            .getBytes(StandardCharsets.UTF_8));
    private final Slot original=new Slot("MAIN","original",null,"hash","42",null,"application/pdf","work","w1");
    private final Slot auto=new Slot("ANSWER_ONLY","companion",null,"verified","12",null,"application/pdf",childKey,"a1");
    private final Item owner=item("work","w1");
    private final Item child=item(childKey,"a1");
    private final Edition main=edition(owner,List.of(original,auto));
    private final Edition accessory=edition(child,List.of(auto.as("MAIN",childKey,"a1")));

    private static Item item(String id,String latest){
        var i=new Item();i.itemId=id;i.latestEditionId=latest;i.rowVersion="1";
        i.format="PDF";i.source="CODEX";i.typeCode="其他";i.title="同名练习";
        return i;
    }
    private static Edition edition(Item i,List<Slot> parts) {
        var e=new Edition();e.itemId=i.itemId;e.editionId=i.latestEditionId;e.files=parts;e.versionLabel="V1";
        return e;
    }
    private Snapshot snapshot(List<Draft> drafts){
        return new Snapshot("space","2","2",null,List.of(),List.of(owner,child),List.of(main,accessory),drafts);
    }
    @Test void projectionUsesStableIdentityAndNeverMutatesSource(){
        var data=PersonalCompanions.project(snapshot(List.of()),List.of());
        assertEquals(List.of(owner),data.items());
        assertEquals(1,data.editions().size());
        var f=data.editions().get(0).files.get(1);
        assertEquals("companion",f.blobId());assertEquals("w1",f.editionId());assertEquals("work",f.itemId());
        assertEquals(childKey,main.files.get(1).itemId());
        assertFalse(PersonalCompanions.generated("different-space",main,auto));
    }
    @Test void oldBindingDoesNotReappearAfterFirstRepair(){
        var prior=new AnswerSet();
        prior.answerSetId="old";prior.editionId=main.editionId;prior.files=main.files;
        main.answerSetId="new";
        main.files=List.of(original,auto.as(auto.slot(),"work","w1"));
        assertEquals(List.of(owner),PersonalCompanions.project(snapshot(List.of()),List.of(prior)).items());
        child.favorite=true;
        assertEquals(2,PersonalCompanions.project(snapshot(List.of()),List.of(prior)).items().size());
    }
    @Test void neverHideTeacherOwnedOrUnverifiedFiles(){
        var ink=new Draft();ink.itemId=childKey;
        assertEquals(2,PersonalCompanions.project(snapshot(List.of(ink)),List.of()).items().size());
        child.favorite=true;
        assertEquals(2,PersonalCompanions.project(snapshot(List.of()),List.of()).items().size());
        child.favorite=false;child.folderId="moved";
        assertEquals(2,PersonalCompanions.project(snapshot(List.of()),List.of()).items().size());
        child.folderId=null;accessory.files=List.of(original.as("MAIN",childKey,"a1"));
        assertEquals(2,PersonalCompanions.project(snapshot(List.of()),List.of()).items().size());
    }
    @Test void missingOrMismatchedPartCannotPublish(){
        var tx=new LibraryTransaction(mock(PersonalLibraryRepository.class),"space",0,null);
        var objects=mock(PersonalBlobs.class);
        var editions=mock(PersonalEditions.class);
        when(objects.require("space","b","PDF")).thenReturn(new PersonalBlobs.Upload("b","PDF","sha",100,
                "application/pdf","bucket",true));
        var job=new Bundle();job.mode="CREATE";job.itemId="book";job.editionId="edition";
        job.main=new PersonalBundles.Part("b","sha");
        assertThrows(ServiceException.class,()->PersonalBundles.publish(editions,objects,tx,job));
        job.answer=new PersonalBundles.Part("b","wrong");
        assertThrows(ServiceException.class,()->PersonalBundles.publish(editions,objects,tx,job));
        assertEquals(0,tx.seq);verifyNoInteractions(editions);
    }
    @Test void keepActualEmbeddedRoleOnly(){
        var objects=mock(PersonalBlobs.class);
        var editions=new PersonalEditions(null,objects);
        var tx=mock(LibraryTransaction.class);
        main.files=List.of(original,auto.as(auto.slot(),"work","w1"));
        when(tx.edition("w1")).thenReturn(main);when(tx.item("work")).thenReturn(owner);
        var req=new SetAnswers();req.setBaseSetId(null);
        req.answers=List.of(new Answer("ANSWER_INLINE","work","w1"));
        assertThrows(ServiceException.class,()->editions.assign(tx,"w1",req));
        req.answers=List.of(new Answer("ANSWER_ONLY","work","w2"));
        assertThrows(ServiceException.class,()->editions.assign(tx,"w1",req));
        req.answers=List.of(new Answer("ANSWER_ONLY","work","w1"));
        assertNotNull(editions.assign(tx,"w1",req).answerSetId);
        assertEquals("companion",main.files.get(1).blobId());
    }
}
