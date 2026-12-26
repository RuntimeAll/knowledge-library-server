package com.ruoyi.knowledge.search.index;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import com.ruoyi.knowledge.search.index.IndexControl.Mode;
import com.ruoyi.knowledge.search.index.IndexSource.Kind;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class IndexControlTest {
    private static Properties status(Path cursor) throws IOException {
        var data=new Properties();
        try (var in=Files.newInputStream(cursor)) { data.load(in); }
        return data;
    }

    private static IndexLedger fixture(long max) {
        var db=mock(JdbcTemplate.class);
        var ledger=spy(new IndexLedger(db,null,new LocalVectors(),new LocalVectors.Postings()));
        when(db.queryForObject(anyString(),eq(Long.class))).thenReturn(max);
        when(db.queryForList(anyString(),eq(Long.class),anyLong(),anyLong(),anyInt())).thenAnswer(call->{
            long first=call.getArgument(2);
            int count=call.getArgument(4);
            return LongStream.rangeClosed(first+1,Math.min(max,first+count)).boxed().toList();
        });
        doNothing().when(ledger).refresh(any(),anyLong());
        doReturn(true).when(ledger).warm(anyInt());
        doReturn(false).when(ledger).hasBacklog();
        doAnswer(call->call.getArgument(0)).when(ledger).process(anyInt(),any(BooleanSupplier.class));
        return ledger;
    }

    @Test void optInIsLimitedToOneProfileAndOneRegularFile(@TempDir Path temporary) throws IOException {
        Path root=temporary.toRealPath(), cursor=root.resolve("checkpoint"), file=root.resolve("index.mode");
        var disabled=IndexControl.choose(false,false,cursor);
        assertEquals(IndexControl.PRODUCTION,IndexControl.choose(false,true,cursor).cursor);
        assertEquals(cursor,IndexControl.choose(true,true,cursor).cursor);
        assertEquals(Mode.RUN,IndexControl.choose(true,false,cursor).mode());
        var control=new IndexControl(false,true,cursor,()->false);
        assertEquals(Mode.OFF,control.mode());
        Files.writeString(file,"RUN\n");
        assertEquals(Mode.OFF,disabled.mode());
        assertEquals(Mode.RUN,control.mode());
        for (String invalid:new String[]{"", "RUN ", "run", "PILOT\nRUN", "true", "RUN\n\n"}) {
            Files.writeString(file,invalid);
            assertEquals(Mode.OFF,control.mode());
        }
        Files.writeString(file,"PILOT\r\n");
        assertEquals(Mode.PILOT,control.mode());
        Files.move(file,root.resolve("other"));
        Files.createSymbolicLink(file,root.resolve("other"));
        assertEquals(Mode.OFF,control.mode());
    }

    @Test void onePilotSurvivesRestartThenRunResumes(@TempDir Path temporary) throws IOException {
        Path root=temporary.toRealPath(), cursor=root.resolve("checkpoint"), file=root.resolve("index.mode");
        var ledger=fixture(200);
        var control=new IndexControl(false,true,cursor,()->false);
        var trial=new IndexWorker(ledger,128,control);
        try {
            trial.tick();
            verifyNoInteractions(ledger.db);
            assertFalse(Files.exists(cursor));
            Files.writeString(file,"PILOT");
            trial.tick();
            trial.tick();
            assertFalse(trial.active());
            assertEquals("PILOT_PAUSED",status(cursor).getProperty("status"));
            assertEquals("4",status(cursor).getProperty("QUESTION"));
            verify(ledger,times(4)).refresh(eq(Kind.QUESTION),anyLong());
            verify(ledger).process(eq(4),any(BooleanSupplier.class));
        } finally { trial.stop(); }
        var worker=new IndexWorker(ledger,32,control);
        try {
            clearInvocations(ledger.db);
            worker.tick();
            verifyNoInteractions(ledger.db);
            Files.writeString(file,"RUN");
            worker.tick();
            worker.tick();
            worker.tick();
            assertTrue(worker.active());
            assertEquals("20",status(cursor).getProperty("QUESTION"));
            verify(ledger,times(3)).process(eq(16),any(BooleanSupplier.class));
            Files.delete(file);
            worker.tick();
            assertEquals("PAUSED",status(cursor).getProperty("status"));
            assertFalse(worker.active());
        } finally { worker.stop(); }
    }

    @Test void backoffAndIdleDoNotOpenConnectionsAndChangesDoNotWaitAMinute(@TempDir Path temporary) throws IOException {
        Path root=temporary.toRealPath(), cursor=root.resolve("checkpoint"), file=root.resolve("index.mode");
        Files.writeString(file,"RUN");
        var busy=new AtomicBoolean(true);
        var ledger=fixture(0);
        var worker=new IndexWorker(ledger,16,new IndexControl(false,true,cursor,busy::get));
        try {
            worker.poll(0);
            assertEquals("BACKOFF",status(cursor).getProperty("status"));
            busy.set(false);
            worker.poll(29_999);
            verifyNoInteractions(ledger.db);
            worker.poll(30_000);
            worker.poll(32_500);
            worker.poll(35_000);
            assertEquals("IDLE",status(cursor).getProperty("status"));
            assertTrue(worker.ready());
            clearInvocations(ledger,ledger.db);
            worker.poll(37_500);
            verifyNoInteractions(ledger,ledger.db);
            worker.enqueue(new SearchIndex.Changed("KP",65));
            worker.poll(40_000);
            verify(ledger).refresh(Kind.KP,65);
            assertTrue(worker.ready());
            verifyNoInteractions(ledger.db);
            worker.poll(95_000);
            verify(ledger.db).queryForObject(anyString(),eq(Long.class));
        } finally { worker.stop(); }
    }

    @Test void burstAndLostEventsShareOneBudgetWithoutStarvingOrdinaryScan(@TempDir Path root) throws IOException {
        var ledger=fixture(200);
        var cursor=root.resolve("checkpoint");
        var worker=new IndexWorker(ledger,128,new IndexControl(true,false,cursor,()->false));
        var page=LongStream.range(0,8).mapToObj(i->new IndexLedger.Recent(901-i,true)).toList();
        doReturn(page).when(ledger).recent(Long.MAX_VALUE,256);
        try {
            for (int i=0;i<20;i++) { worker.enqueue(new SearchIndex.Changed("METHOD",i+1)); }
            worker.poll(0);
            verify(ledger,times(16)).refresh(any(),anyLong());
            verify(ledger,times(8)).refresh(eq(Kind.METHOD),anyLong());
            verify(ledger).refresh(Kind.QUESTION,901);
            verify(ledger).refresh(Kind.QUESTION,898);
            verify(ledger,times(0)).refresh(Kind.QUESTION,897);
            assertEquals("4",status(cursor).getProperty("recent"));
            assertEquals("4",status(cursor).getProperty("QUESTION"));
            assertEquals("8",status(cursor).getProperty("events"));
            worker.poll(2_500);
            verify(ledger).recent(897L,256);
        } finally { worker.stop(); }
    }

    @Test void pressureDuringPageDoesNotAdvanceCursorOrStartVectors(@TempDir Path root) throws IOException {
        var ledger=fixture(200);
        var cursor=root.resolve("checkpoint");
        var busy=new AtomicBoolean();
        var worker=new IndexWorker(ledger,16,new IndexControl(true,false,cursor,busy::get));
        doAnswer(c->{ busy.set(true); return null; }).when(ledger).refresh(Kind.QUESTION,1);
        try {
            worker.poll(0);
            verify(ledger,times(1)).refresh(any(),anyLong());
            verify(ledger,times(0)).process(anyInt(),any(BooleanSupplier.class));
            assertFalse(status(cursor).containsKey("QUESTION"));
            assertEquals("BACKOFF",status(cursor).getProperty("status"));
            busy.set(false);
            clearInvocations(ledger.db);
            worker.poll(29_999);
            verifyNoInteractions(ledger.db);
            doNothing().when(ledger).refresh(Kind.QUESTION,1);
            worker.poll(30_000);
            assertEquals("16",status(cursor).getProperty("QUESTION"));
        } finally { worker.stop(); }
    }

    @Test void saturatedQueueDrainsBeforeLimitedDiscoveryAndResumes(@TempDir Path root) throws IOException {
        var ledger=fixture(200);
        var cursor=root.resolve("checkpoint");
        var worker=new IndexWorker(ledger,128,new IndexControl(true,false,cursor,()->false));
        doReturn(true).when(ledger).hasBacklog();
        doReturn(true).when(ledger).filledPage();
        doReturn(java.util.List.of(new IndexLedger.Recent(901,true))).when(ledger).recent(Long.MAX_VALUE,256);
        try {
            for (int i=0;i<2;i++) { worker.enqueue(new SearchIndex.Changed("METHOD",i+1)); }
            for (int i=0;i<3;i++) { worker.poll(i*2500L); }
            verify(ledger,times(3)).process(eq(16),any(BooleanSupplier.class));
            verify(ledger,times(0)).refresh(any(),anyLong());
            verifyNoInteractions(ledger.db);
            assertEquals("2",status(cursor).getProperty("queued"));
            worker.poll(7_500);
            verify(ledger,times(4)).refresh(any(),anyLong());
            verify(ledger,times(2)).refresh(eq(Kind.METHOD),anyLong());
            verify(ledger).refresh(Kind.QUESTION,901);
            verify(ledger).refresh(Kind.QUESTION,1);
            assertEquals("1",status(cursor).getProperty("scanned"));
            assertEquals("0",status(cursor).getProperty("queued"));
            doReturn(false).when(ledger).hasBacklog();
            worker.poll(10_000);
            assertEquals("0",status(cursor).getProperty("scanned"));
            worker.poll(12_500);
            assertEquals("16",status(cursor).getProperty("scanned"));
        } finally { worker.stop(); }
    }

    @Test void interruptedFullClaimKeepsBackpressureAfterThirtySeconds(@TempDir Path root) throws IOException {
        var ledger=fixture(200);
        var cursor=root.resolve("checkpoint");
        var busy=new AtomicBoolean();
        var worker=new IndexWorker(ledger,16,new IndexControl(true,false,cursor,busy::get));
        doReturn(true).when(ledger).filledPage();
        doAnswer(c->{ busy.set(true); return 1; }).when(ledger).process(anyInt(),any(BooleanSupplier.class));
        try {
            worker.poll(0);
            assertEquals("BACKOFF",status(cursor).getProperty("status"));
            verify(ledger,times(16)).refresh(any(),anyLong());
            busy.set(false);
            clearInvocations(ledger.db);
            worker.poll(29_999);
            verifyNoInteractions(ledger.db);
            worker.poll(30_000);
            verify(ledger,times(2)).process(eq(16),any(BooleanSupplier.class));
            verify(ledger,times(16)).refresh(any(),anyLong());
            verifyNoInteractions(ledger.db);
        } finally { worker.stop(); }
    }

    @Test void removalDuringAPageStopsBeforeNextSource(@TempDir Path temporary) throws IOException {
        Path root=temporary.toRealPath(), cursor=root.resolve("checkpoint"), file=root.resolve("index.mode");
        Files.writeString(file,"RUN");
        var ledger=fixture(200);
        doAnswer(c->{ Files.delete(file);return null; }).when(ledger).refresh(Kind.QUESTION,1);
        var worker=new IndexWorker(ledger,16,new IndexControl(false,true,cursor,()->false));
        try {
            worker.tick();
            verify(ledger,times(1)).refresh(any(),anyLong());
            verify(ledger,times(0)).process(anyInt(),any(BooleanSupplier.class));
            assertEquals("PAUSED",status(cursor).getProperty("status"));
            assertFalse(status(cursor).containsKey("QUESTION"));
        } finally { worker.stop(); }
    }
}
