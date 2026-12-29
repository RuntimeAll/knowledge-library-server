package com.ruoyi.knowledge.personallibrary;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.SecurityUtils;
import com.ruoyi.knowledge.domain.KbOutline;
import com.ruoyi.knowledge.domain.KbOutlineNode;
import com.ruoyi.knowledge.personallibrary.LibraryModels.*;
import com.ruoyi.knowledge.service.IKbOutlineService;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class Personal82Test {
    final PersonalLibraryRepository db = mock(PersonalLibraryRepository.class);
    final PersonalBlobs blobs = mock(PersonalBlobs.class);
    final PersonalEditions editions = new PersonalEditions(null,blobs);
    final LibraryTransaction tx = new LibraryTransaction(db,"mine",0,null);
    final Item item = new Item();
    final Edition target = new Edition();
    final String paper = "a".repeat(64);
    final String analysis = "b".repeat(64);
    final String answer = "c".repeat(64);

    private Slot part(String role,String hash) {
        return new Slot(role,null,"book-member-"+role,hash,"15",1,"application/pdf","file","v2");
    }
    private Companion givenPdf() {
        item.itemId="file";item.format="PDF";item.source="PRODUCT";item.lastDraftId="handwriting";
        target.itemId="file";target.editionId="v2";target.rowVersion="5";target.workId="public-book";
        target.files=List.of(part("MAIN",paper));
        when(db.row("mine","item","file",Item.class,true)).thenReturn(item);
        when(db.row("mine","edition","v2",Edition.class,true)).thenReturn(target);
        when(blobs.require("mine","new","PDF")).thenReturn(
                new PersonalBlobs.Upload("new","PDF",analysis,234L,"application/pdf","private",true));
        Companion r=new Companion();
        r.itemId="file";r.slot="ANSWER_INLINE";r.blobId="new";r.sha256=analysis;
        r.mainSha256=paper;r.spaceId="mine";r.opId="op";r.deviceId="tablet";r.setBaseSetId(null);
        return r;
    }

    @Test void oneSlotIsPrivateAndNeverMutatesTheOtherAttachmentsOrInk() {
        var r=givenPdf();
        var other=part("ANSWER_ONLY",answer);
        var appendix=part("ANSWER_INLINE-3",answer);
        target.answerSetId="prior";
        r.setBaseSetId("prior");
        target.files=List.of(target.files.get(0),other,part("ANSWER_INLINE","old"),appendix);
        var original=target.files;
        var out=editions.companion(tx,"v2",r);
        assertEquals("file",out.itemId);assertEquals("v2",out.editionId);
        assertNotEquals("prior",out.answerSetId);assertEquals(target.answerSetId,out.answerSetId);
        assertEquals(4,target.files.size());
        assertSame(original.get(0),target.files.get(0));
        assertSame(other,target.files.get(1));assertSame(appendix,target.files.get(3));
        assertEquals("new",target.files.get(2).blobId());assertEquals(analysis,target.files.get(2).sha256());
        assertEquals("old",original.get(2).sha256());
        assertEquals("handwriting",item.lastDraftId);
        verify(db).save(eq("mine"),argThat(row->row instanceof AnswerSet a && "prior".equals(a.previousSetId)),eq(0L),eq(1L));
        verify(db).save("mine",target,5L,2L);
        verify(blobs).syncEdition("mine",target);
        verify(db,never()).save(anyString(),isA(Item.class),anyLong(),anyLong());
        verify(db,never()).save(anyString(),isA(Draft.class),anyLong(),anyLong());
        assertThrows(ServiceException.class,()->editions.companion(tx,"v2",r));
        r.setBaseSetId(out.answerSetId);
        assertEquals(out.answerSetId,editions.companion(tx,"v2",r).answerSetId);
        assertEquals(2,tx.seq);
    }

    @Test void explicitNullCreatesFirstAnswerOnTheSelectedVersionAndPublishesOnlyOnce() {
        var r=givenPdf();r.slot="ANSWER_ONLY";
        var request=LibraryData.JSON.readValue(LibraryData.JSON.writeValueAsString(r),Companion.class);
        assertTrue(request.setPresent);
        when(db.open(7L,"mine",true)).thenReturn(tx);
        var service=new PersonalLibraryService(db,null,blobs,editions);
        try(var security=mockStatic(SecurityUtils.class)){
            security.when(SecurityUtils::getUserId).thenReturn(7L);
            var out=service.transact("companion","v2",request);
            assertNotNull(out.answerSetId);assertEquals("mine",out.spaceId);assertEquals("op",out.opId);
            assertEquals("ANSWER_ONLY",target.files.get(1).slot());
            when(db.replay("mine","op",LibraryData.fingerprint("companion/v2",request))).thenReturn(out);
            assertSame(out,service.transact("companion","v2",request));
            verify(db,times(1)).publish(tx);
            when(db.open(8L,"mine",true)).thenThrow(new ServiceException("空间不一致",403));
            security.when(SecurityUtils::getUserId).thenReturn(8L);
            assertThrows(ServiceException.class,()->service.transact("companion","v2",request));
        }
    }

    @Test void rejectsStaleOrWrongTargetBeforeMutation() {
        var r=givenPdf();
        var original=target.files;
        r.setPresent=false;assertThrows(ServiceException.class,()->editions.companion(tx,"v2",r));
        r.setBaseSetId("wrong");assertThrows(ServiceException.class,()->editions.companion(tx,"v2",r));
        r.setBaseSetId(null);
        r.slot="MAIN";assertThrows(ServiceException.class,()->editions.companion(tx,"v2",r));
        r.slot="ANSWER_ONLY";
        target.itemId="other";assertThrows(ServiceException.class,()->editions.companion(tx,"v2",r));
        target.itemId="file";
        target.retentionState="RECYCLED";assertThrows(ServiceException.class,()->editions.companion(tx,"v2",r));
        target.retentionState=null;
        r.mainSha256=answer;assertThrows(ServiceException.class,()->editions.companion(tx,"v2",r));
        verifyNoInteractions(blobs);
        r.mainSha256=paper;r.sha256=answer;assertThrows(ServiceException.class,()->editions.companion(tx,"v2",r));
        when(blobs.require("mine","new","PDF")).thenThrow(new ServiceException("文件不属于本空间",403));
        assertThrows(ServiceException.class,()->editions.companion(tx,"v2",r));
        assertSame(original,target.files);assertEquals(0L,tx.seq);
    }

    private KbOutlineNode node(long id,Long parent,String name) {
        var n=new KbOutlineNode();n.setId(id);n.setParentId(parent);n.setTitle(name);n.setSortOrder((int)id);
        n.setKpIds(List.of(100L,101L));return n;
    }
    @Test void generateOnlyChaptersEvenWithManyNestedNodesAndReuseExistingFolders() {
        var outlines=mock(IKbOutlineService.class);
        var book=new KbOutline();book.setId(34L);book.setGrade("G7");book.setTerm("FIRST");
        book.setSubject("MATH");book.setCatalogKind("TEXTBOOK");book.setStatus("CONFIRMED");
        var nodes=new ArrayList<KbOutlineNode>();
        nodes.add(node(2,10L,"1.1 从自然数到有理数"));nodes.add(node(3,2L,"知识点"));
        nodes.add(node(10,null,"有理数"));nodes.add(node(20,0L,"整式"));
        for(long i=30;i<85;i++) nodes.add(node(i,20L,"课时 "+i));
        book.setNodes(nodes);when(outlines.get(34L)).thenReturn(book);
        var folders=new ArrayList<Folder>();
        when(db.rows("mine","folder",Folder.class)).thenReturn(folders);
        when(db.row(eq("mine"),eq("folder"),anyString(),eq(Folder.class),eq(true))).thenAnswer(call->
                folders.stream().filter(f->f.folderId.equals(call.getArgument(2))).findFirst().orElseThrow());
        doAnswer(call->{Folder f=call.getArgument(1);if(!folders.contains(f))folders.add(f);return null;})
                .when(db).save(eq("mine"),any(Folder.class),anyLong(),anyLong());
        var service=new PersonalSources(outlines,null,null,null,null);
        var op=new Operation();op.outlineId="34";
        tx.createFolder("subject",null,"数学",null);
        tx.createFolder("book","subject","七上",null);
        tx.createFolder("mine1","book","有理数",null);
        var first=service.generate(tx,op);
        assertEquals("book",first.folderId);
        assertEquals(List.of("数学","七上","有理数","整式"),folders.stream().map(f->f.name).toList());
        assertEquals("outline:34:10",folders.get(2).outlineSourceKey);
        long after=tx.seq;
        assertEquals(first.folderId,service.generate(tx,op).folderId);
        assertEquals(after,tx.seq);
        var preserved=tx.createFolder("old","mine1","用户旧目录","outline:34:2");
        folders.get(2).name="保留老师的命名"; folders.get(3).trashedAt="now";
        service.generate(tx,op);
        assertEquals("保留老师的命名",folders.get(2).name);
        assertEquals("mine1",preserved.parentId);assertEquals(5,folders.size());
        assertEquals(59,book.getNodes().size());
        nodes.add(node(200,201L,"断链"));
        assertThrows(ServiceException.class,()->service.generate(tx,op));
    }
}
