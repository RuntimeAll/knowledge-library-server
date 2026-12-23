package com.ruoyi.knowledge.search.index;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import javax.sql.DataSource;

class SearchIndexTest {
    private final LocalVectors vectors=new LocalVectors();
    private byte[] encode(String text) { return LocalVectors.pack(vectors.encode(text)); }
    private final String group="""
            <p>用圆规</p><div data-kb-role="group">
            <div data-item-key="P1">从短到长排序</div><div data-item-key="P2">移动时开口</div>
            </div><p data-part="answer">严禁携带答案</p>
            """;

    @Test void sparseCosineIsNormalizedAndStable() {
        byte[] a=encode("圆规 １２３");
        assertArrayEquals(a,encode("圆规 123"));
        var query=LocalVectors.unpack(a);
        assertEquals(1,LocalVectors.cosine(query,a),.00001);
        assertEquals(0,LocalVectors.cosine(query,encode("白云蓝天")),.00001);
        assertThrows(IllegalArgumentException.class,()->LocalVectors.unpack(new byte[]{1,2,3}));
        assertThrows(IllegalArgumentException.class,()->LocalVectors.unpack(new byte[8]));
        assertThrows(IllegalArgumentException.class,()->LocalVectors.pack(Map.of(1,Float.NaN)));
        assertTrue(vectors.encode("  ").isEmpty());
    }

    @Test void boundedPostingsAndConceptExpansion() {
        var postings=new LocalVectors.Postings();
        // An approved alias enters a dictionary projection, not question metadata.
        byte[] alias=encode("移多补少 匀一匀");
        postings.index(7,alias);
        postings.index(7,alias);
        var q=vectors.encode("匀一匀");
        assertEquals(List.of(7L),postings.candidates(q,4).ids());
        for (long i=8;i<200;i++) { postings.index(i,alias); }
        var hits=postings.candidates(q,3);
        assertEquals(3,hits.ids().size());
        assertTrue(hits.limited());
    }

    @Test void currentQuestionAndPartsDoNotLeakSiblings() {
        var docs=IndexSource.question(42,3,group,"288","几何","[\"P1\",\"P2\"]");
        assertEquals(List.of("","P1","P2"),docs.stream().map(IndexSource.Doc::part).toList());
        assertEquals("r:288",docs.get(1).version());
        assertTrue(docs.get(1).text().contains("圆规"));
        assertTrue(docs.get(1).text().contains("从短到长"));
        assertFalse(docs.get(1).text().contains("开口"));
        assertFalse(docs.stream().anyMatch(v->v.text().contains("答案")));
        var changed=IndexSource.question(42,4,group.replace("排序","排列"),"289","几何","[\"P1\",\"P2\"]");
        assertArrayEquals(docs.get(2).hash(),changed.get(2).hash());
        assertFalse(Arrays.equals(docs.get(1).hash(),changed.get(1).hash()));
    }

    @Test void unprovenPartsUseWholeOnly() {
        assertEquals(1,IndexSource.question(1,9,group,"42",null,"[\"P2\",\"P1\"]").size());
        var legacy=IndexSource.question(1,9,group,null,null,"[\"P1\",\"P2\"]");
        assertEquals(1,legacy.size());
        assertEquals("v:9",legacy.get(0).version());
        assertTrue(IndexSource.question(1,9,"<img src='kb-asset:123'>",null,null,null).get(0).text().isEmpty());
    }

    @Test void imageOnlyItemCannotBorrowSharedText() {
        var groupWithImage = group.replace("移动时开口","<img src='kb-asset:123'>");
        var docs=IndexSource.question(1,4,groupWithImage,"288","几何","[\"P1\",\"P2\"]");
        assertEquals(3,docs.size());
        assertEquals("P2",docs.get(2).part());
        assertTrue(docs.get(2).text().isEmpty());
    }

    @Test void timeoutDoesNotDiscardOtherChannel() {
        var full=new SearchIndex.Recall(List.of(new SearchIndex.Hit(1,"P1","r:9","FULLTEXT",2)),List.of(),false);
        var slow=new CompletableFuture<SearchIndex.Recall>();
        assertEquals(List.of("VECTOR_TIMEOUT"),SearchIndex.await(slow,0,"VECTOR").gaps());
        assertTrue(slow.isCancelled());
        assertEquals(full,SearchIndex.await(CompletableFuture.completedFuture(full),0,"FULLTEXT"));
        assertTrue(SearchIndex.await(null,0,"FULLTEXT").limited());
    }

    @Test void disabledWorkerAndEmptyQueryDoNotTouchDatabase(@TempDir Path folder) {
        DataSource ds=mock(DataSource.class);
        var service=new SearchIndex(ds,vectors,false,8,200,30,folder.resolve("scan"));
        try {
            service.start();
            service.changed(new SearchIndex.Changed("KP",42));
            assertTrue(service.recall(" ",10).hits().isEmpty());
            assertTrue(service.recall("abc",0).hits().isEmpty());
            verifyNoInteractions(ds);
        } finally { service.close(); }
    }
}
