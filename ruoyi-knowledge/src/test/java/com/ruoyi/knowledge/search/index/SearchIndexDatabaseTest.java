package com.ruoyi.knowledge.search.index;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import java.io.DataInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import com.ruoyi.knowledge.search.index.IndexSource.Kind;

/** Opt-in only: one nonforked JVM, one loopback connection, all DML on connection-local temporary tables. */
@EnabledIfSystemProperty(named="kb.index.fixture",matches="isolated-no228")
class SearchIndexDatabaseTest {
    private static final String URL="jdbc:mysql://127.0.0.1:23308/kb_development?autoReconnect=false&allowMultiQueries=false&connectTimeout=3000&socketTimeout=10000";

    @Test void ledgerAndRecall(@TempDir Path tmp) throws Exception {
        var input=new DataInputStream(System.in);
        assertEquals(228_023_308,input.readInt());
        String uuid=read(input);
        try (var conn=DriverManager.getConnection(URL,"kb_developer",read(input))) {
            var ds=new SingleConnectionDataSource(conn,true);
            var jdbc=new JdbcTemplate(ds);
            jdbc.setQueryTimeout(3);
            assertEquals(Boolean.TRUE,jdbc.queryForObject("""
                SELECT DATABASE()='kb_development' AND @@port=23308 AND @@server_uuid=?
                AND SUBSTRING_INDEX(CURRENT_USER(),'@',1)='kb_developer'
                """,Boolean.class,uuid));
            // Test the real FULLTEXT operator without adding, downloading or displaying any business row.
            assertEquals(0,jdbc.queryForObject("""
                SELECT COUNT(*) FROM kb_search_document WHERE object_id=?
                AND MATCH(search_text) AGAINST (? IN NATURAL LANGUAGE MODE)
                """,Integer.class,Long.MAX_VALUE,"幽篁戊戌孤岛零零二二八"));
            assertTrue(jdbc.queryForList(IndexSource.METHOD_REVERSE,Long.MAX_VALUE,1).isEmpty());
            assertTrue(jdbc.queryForList(IndexSource.KP_REVERSE,Long.MAX_VALUE,1,
                    Long.MAX_VALUE,1,Long.MAX_VALUE,1,1).isEmpty());
            fixtures(conn,jdbc);
            var tx=new TransactionTemplate(new DataSourceTransactionManager(ds));
            var calls=new AtomicInteger();
            SearchEmbedding cpu=new SearchEmbedding() {
                public String version() { return "fixture-local-1"; }
                public Map<Integer,Float> encode(String s) { calls.incrementAndGet();return new LocalVectors().encode(s); }
            };
            var postings=new LocalVectors.Postings();
            var ledger=new IndexLedger(jdbc,tx,cpu,postings);
            var engine=new IndexRecall(jdbc,cpu,postings);
            tx.executeWithoutResult(status->{
                status.setRollbackOnly();
                seed(jdbc);
                checkResume(tmp,ledger,jdbc,calls);
                var ranked=engine.vector("线段从短到长排序",8);
                assertTrue(ranked.hits().stream().anyMatch(h->h.questionId()==1 && h.partKey().equals("P1")
                        && h.sourceVersion().equals("r:5") && h.channel().equals("VECTOR")));
                assertFalse(ranked.hits().stream().anyMatch(h->h.questionId()==2));
                int used=calls.get();
                jdbc.update("UPDATE kb_question SET row_version=2,stem_html=REPLACE(stem_html,'排序','排列') WHERE id=1");
                jdbc.update("UPDATE kb_question_content SET current_revision_id=6 WHERE public_question_id=1");
                assertTrue(engine.vector("线段从短到长排序",8).hits().isEmpty(),"stale revision");
                ledger.refresh(Kind.QUESTION,1);
                assertEquals(1,count(jdbc,"state='READY' AND part_key='P2' AND source_version='r:6'"));
                assertEquals(2,ledger.process(10));
                assertEquals(used+3,calls.get(),"one query and only the changed question and P1");
                jdbc.update("UPDATE kb_question SET status='DELETED' WHERE id=1");
                assertTrue(engine.vector("线段从短到长排序",8).hits().isEmpty(),"old eligible index");
                ledger.refresh(Kind.QUESTION,1);
                assertEquals(3,count(jdbc,"state='RETIRED' AND embedding IS NULL"));
                jdbc.update("UPDATE kb_question SET status='DRAFT' WHERE id=1");
                ledger.refresh(Kind.QUESTION,1);
                assertEquals(3,count(jdbc,"state='RETIRED'"));
                ledger.refresh(Kind.KP,1);
                ledger.refresh(Kind.METHOD,1);
                assertEquals(2,count(jdbc,"object_kind IN ('METHOD','KP') AND state='PENDING'"));
                assertEquals(1,count(jdbc,"search_text LIKE '%匀一匀%' AND search_text NOT LIKE '%无法确认%'"));
                exerciseRecovery(ledger,jdbc,cpu,tx);
                verifyLateCompletion(ledger,jdbc,cpu);
                checkRestoredEvent(tmp,ledger,jdbc);
                checkRecent(tmp,ledger,jdbc);
                checkSaturatedClaims(ledger,jdbc);
            });
            assertEquals(0,count(jdbc,"1=1"),"all synthetic documents rolled back");
            assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM kb_question",Integer.class));
        }
    }

    private static void checkResume(Path tmp,IndexLedger ledger,JdbcTemplate jdbc,AtomicInteger calls) {
        Path state=tmp.resolve("scan.properties");
        var worker=new IndexWorker(ledger,1,state);
        try {
            worker.tick();
            assertFalse(worker.ready(),"first source page is not full coverage");
            assertEquals(2,count(jdbc,"state='READY'"));
            assertEquals(1,count(jdbc,"state='PENDING'"));
            assertEquals(2,calls.get());
            ledger.refresh(Kind.QUESTION,1);
            assertEquals(1,ledger.process(10));
            assertEquals(3,count(jdbc,"state='READY'"));
            assertEquals(0,ledger.process(10));
            assertEquals(3,calls.get());
        } catch (java.io.IOException e) {throw new IllegalStateException(e);}
        finally {worker.stop();}
        var restarted=new IndexWorker(ledger,1,state);
        try {restarted.tick();}
        catch (java.io.IOException e) {throw new IllegalStateException(e);}
        finally {restarted.stop();}
        assertEquals(1,count(jdbc,"state='NO_TEXT' AND object_id=2"));
        assertEquals(3,calls.get());
    }

    private static void exerciseRecovery(IndexLedger ledger,JdbcTemplate jdbc,SearchEmbedding cpu,TransactionTemplate tx) {
        var stale=ledger.claim(1).get(0);
        jdbc.update("UPDATE kb_search_document SET retry_at=DATE_SUB(NOW(3),INTERVAL 1 SECOND) WHERE state='RUNNING'");
        var reclaimed=ledger.claim(1).get(0);
        // A pending sibling may precede a timed-out job.
        if (stale.id()!=reclaimed.id()) { reclaimed=ledger.claim(1).get(0); }
        assertEquals(stale.id(),reclaimed.id());
        assertNotEquals(stale.key(),reclaimed.key());
        assertEquals(0,ledger.finish(stale,null));
        assertEquals(1,ledger.finish(reclaimed,LocalVectors.pack(cpu.encode(reclaimed.text()))));
        assertEquals(0,ledger.finish(stale,LocalVectors.pack(cpu.encode(stale.text()))));
        var cold=new LocalVectors.Postings();
        assertTrue(new IndexLedger(jdbc,tx,cpu,cold).warm(64));
        assertFalse(cold.candidates(cpu.encode(reclaimed.text()),4).ids().isEmpty());
        jdbc.update("UPDATE kb_search_document SET embedding=X'00' WHERE state='READY'");
        assertTrue(ledger.warm(64));
        assertEquals(1,count(jdbc,"state='PENDING' AND last_error_code='INVALID_VECTOR'"));
        assertTrue(ledger.hasBacklog());
        jdbc.update("UPDATE kb_search_document SET retry_at=DATE_SUB(NOW(3),INTERVAL 1 SECOND) WHERE state='RUNNING'");
        assertEquals(2,ledger.process(10));
        assertFalse(ledger.hasBacklog());
    }

    private static void verifyLateCompletion(IndexLedger ledger,JdbcTemplate jdbc,SearchEmbedding cpu) {
        jdbc.update("UPDATE kb_kp SET row_version=2,name='线段长短' WHERE id=1");
        ledger.refresh(Kind.KP,1);
        var late=ledger.claim(1).get(0);
        jdbc.update("UPDATE kb_kp SET row_version=3,name='线段大小' WHERE id=1");
        assertEquals(0,ledger.finish(late,LocalVectors.pack(cpu.encode(late.text()))));
        assertEquals(1,count(jdbc,"state='PENDING' AND source_version LIKE 'v:3:%' AND embedding IS NULL"));
        var fresh=ledger.claim(1).get(0);
        assertEquals(1,ledger.finish(fresh,null));
        assertTrue(ledger.claim(1).isEmpty());
        assertEquals(1,count(jdbc,"state='FAILED' AND last_error_code='VECTOR_FAILED' AND retry_at>NOW(3)"));
        jdbc.update("UPDATE kb_search_document SET retry_at=DATE_SUB(NOW(3),INTERVAL 1 SECOND) WHERE state='FAILED'");
        assertEquals(1,ledger.process(10));
        assertEquals(2,count(jdbc,"state='READY'"));
        jdbc.update("UPDATE kb_method SET status='RETIRED' WHERE id=1");
        ledger.refresh(Kind.METHOD,1);
        assertEquals(1,count(jdbc,"state='RETIRED' AND object_kind='METHOD' AND embedding IS NULL"));
    }

    private static void checkRestoredEvent(Path tmp,IndexLedger ledger,JdbcTemplate jdbc) {
        var worker=new IndexWorker(ledger,1,tmp.resolve("scan.properties"));
        try {
            worker.tick();
            worker.tick();
            worker.tick();
            assertTrue(worker.ready());
            jdbc.update("UPDATE kb_method SET status='ACTIVE' WHERE id=1");
            worker.enqueue(new SearchIndex.Changed("METHOD",1));
            assertFalse(worker.ready());
            worker.tick();
            assertTrue(worker.ready());
            assertEquals(1,count(jdbc,"state='READY' AND object_kind='METHOD'"));
        } catch (java.io.IOException e) { throw new IllegalStateException(e); }
        finally { worker.stop(); }
    }

    private static void checkRecent(Path tmp,IndexLedger ledger,JdbcTemplate jdbc) {
        // Model a lost event with the ordinary scan still pinned to its previous upper bound.
        Path state=tmp.resolve("recent.properties");
        var records=new java.util.ArrayList<Object[]>();
        for (int i=1;i<=425;i++) {
            records.add(new Object[]{10000+i,"新题 "+i,i<=175?"READY":"DRAFT"});
        }
        jdbc.batchUpdate("INSERT INTO kb_question VALUES(?,1,?,NULL,?,'EXERCISE')",records);
        var control=new IndexControl(true,false,state,()->false);
        var worker=new IndexWorker(ledger,16,control);
        try {
            java.nio.file.Files.writeString(state,"model="+ledger.modelVersion()+"\nQUESTION=2\nQUESTION.until=2\n");
            worker.poll(0);
            assertEquals(4,count(jdbc,"object_id>10000 AND state='READY'"));
            for (int i=1;i<=48;i++) { worker.poll(i*2500L); }
            assertEquals(175,count(jdbc,"object_id>10000 AND state='READY' AND source_version='v:1'"));
            assertEquals(0,count(jdbc,"object_id>10175"));
        } catch (java.io.IOException e) { throw new IllegalStateException(e); }
        finally { worker.stop(); }

        jdbc.update("UPDATE kb_question SET status='DELETED' WHERE id=10175");
        jdbc.update("UPDATE kb_question SET row_version=2,stem_html='变更' WHERE id=10174");
        jdbc.update("UPDATE kb_question SET status='READY' WHERE id=10425");
        var restart=new IndexWorker(ledger,16,control);
        try {
            restart.poll(0);
            assertEquals(1,count(jdbc,"object_id=10175 AND state='RETIRED' AND embedding IS NULL"));
            assertEquals(1,count(jdbc,"object_id=10174 AND state='READY' AND source_version='v:2' AND search_text='变更'"));
            assertEquals(1,count(jdbc,"object_id=10425 AND state='READY'"));
            assertEquals(175,count(jdbc,"object_id>10000 AND state='READY'"));
        } catch (java.io.IOException e) { throw new IllegalStateException(e); }
        finally { restart.stop(); }
    }

    private static void checkSaturatedClaims(IndexLedger ledger,JdbcTemplate jdbc) {
        // Synthetic equivalent of 238 pending + 150 running (101 expired). No source or claim is copied.
        var records=new java.util.ArrayList<Object[]>();
        for (int i=1;i<=388;i++) { records.add(new Object[]{20000+i,"待建题 "+i}); }
        jdbc.batchUpdate("INSERT INTO kb_question VALUES(?,1,?,NULL,'READY','EXERCISE')",records);
        for (int i=1;i<=388;i++) { ledger.refresh(Kind.QUESTION,20000+i); }
        jdbc.update("""
            UPDATE kb_search_document SET state='RUNNING',batch_key='prior',
                retry_at=IF(object_id<=20101,DATE_SUB(NOW(3),INTERVAL 1 SECOND),DATE_ADD(NOW(3),INTERVAL 1 HOUR))
            WHERE object_id BETWEEN 20001 AND 20150
            """);
        assertEquals(238,count(jdbc,"state='PENDING'"));
        assertEquals(101,count(jdbc,"state='RUNNING' AND retry_at<=NOW(3)"));
        for (String state:List.of("RUNNING","PENDING","FAILED")) {
            var plan=jdbc.queryForMap("EXPLAIN "+IndexLedger.claimSql(state),state,ledger.modelVersion(),16);
            assertEquals("idx_search_pending",plan.get("key"));
            assertFalse(String.valueOf(plan.get("Extra")).contains("filesort"));
        }
        assertEquals(16,ledger.process(16));
        assertEquals(8,count(jdbc,"object_id BETWEEN 20001 AND 20101 AND state='READY'"));
        assertEquals(8,count(jdbc,"object_id>20150 AND state='READY'"));
        assertEquals(49,count(jdbc,"batch_key='prior' AND retry_at>NOW(3)"));

        // Return only the unfinished portion of our lease on a pressure stop, never another owner's rows.
        var allowed=new AtomicInteger();
        assertEquals(1,ledger.process(16,()->allowed.incrementAndGet()<=3));
        assertEquals(49,count(jdbc,"state='RUNNING' AND retry_at>NOW(3)"));
        assertEquals(49,count(jdbc,"batch_key='prior' AND retry_at>NOW(3)"));
        assertEquals(15,count(jdbc,"state='RUNNING' AND batch_key<>'prior' AND retry_at<=NOW(3)"));
        jdbc.update("""
            UPDATE kb_search_document SET state='FAILED',retry_at=DATE_SUB(NOW(3),INTERVAL 1 SECOND)
            WHERE object_id BETWEEN 20380 AND 20388
            """);
        assertEquals(16,ledger.process(16));
        assertEquals(2,count(jdbc,"object_id BETWEEN 20380 AND 20388 AND state='READY'"));
        for (int i=0;i<25;i++) { ledger.process(16); }
        assertEquals(339,count(jdbc,"object_id>20000 AND state='READY'"));
        assertEquals(49,count(jdbc,"object_id>20000 AND state='RUNNING'"));
        jdbc.update("UPDATE kb_search_document SET retry_at=DATE_SUB(NOW(3),INTERVAL 1 SECOND) WHERE state='RUNNING'");
        assertEquals(16,ledger.process(16),"remaining capacity must be reusable by expired leases");
        for (int i=0;i<3;i++) { ledger.process(16); }
        assertEquals(388,count(jdbc,"object_id>20000 AND state='READY'"));
        assertFalse(ledger.hasBacklog());
        System.out.println("QA228 queue 238+150, expired 101, 388 READY, live leases respected, no filesort");
    }

    private static String read(DataInputStream in) throws Exception {
        int n=in.readInt();
        if (n<=0 || n>1024) { throw new IllegalStateException("invalid input"); }
        byte[] bytes=in.readNBytes(n);
        try {return new String(bytes,StandardCharsets.UTF_8);}
        finally {Arrays.fill(bytes,(byte)0);}
    }

    private static int count(JdbcTemplate db,String where) {
        return db.queryForObject("SELECT COUNT(*) FROM kb_search_document WHERE "+where,Integer.class);
    }

    private static void fixtures(Connection c,JdbcTemplate jdbc) throws Exception {
        // CREATE TEMPORARY shadows the business names on this connection only. Fail closed on any error.
        String shape;
        try (var stmt=c.createStatement();var result=stmt.executeQuery("SHOW CREATE TABLE kb_search_document")) {
            if (!result.next()) { throw new IllegalStateException("index missing"); }
            shape=result.getString(2);
        }
        String sql=shape.replaceFirst("^CREATE TABLE ","CREATE TEMPORARY TABLE ")
                .replaceAll("(?m)^ +FULLTEXT KEY .*\\R","").replaceAll("CONSTRAINT [^\\s]+ CHECK ","CHECK ");
        assertTrue(sql.startsWith("CREATE TEMPORARY TABLE ") && !sql.contains("FULLTEXT") && !sql.contains(";"));
        jdbc.execute(sql);
        jdbc.execute("CREATE TEMPORARY TABLE kb_question(id BIGINT PRIMARY KEY,row_version BIGINT,stem_html TEXT,v2_record_json JSON,status VARCHAR(16),content_kind VARCHAR(16)) ENGINE=InnoDB");
        jdbc.execute("CREATE TEMPORARY TABLE kb_question_content(id BIGINT PRIMARY KEY,public_question_id BIGINT,current_revision_id BIGINT,context_type VARCHAR(32)) ENGINE=InnoDB");
        jdbc.execute("CREATE TEMPORARY TABLE kb_question_content_revision(id BIGINT PRIMARY KEY,content_id BIGINT,snapshot_json JSON) ENGINE=InnoDB");
        jdbc.execute("CREATE TEMPORARY TABLE kb_kp(id BIGINT PRIMARY KEY,subject VARCHAR(32),row_version BIGINT,name TEXT,description TEXT) ENGINE=InnoDB");
        for (String table:List.of("kb_kp_alias","kb_method_alias","kb_method","kb_method_revision")) {
            try (var stmt=c.createStatement();var rs=stmt.executeQuery("SHOW CREATE TABLE "+table)) {
                assertTrue(rs.next());
                String definition=rs.getString(2).replaceFirst("^CREATE TABLE ","CREATE TEMPORARY TABLE ")
                        .replaceAll("(?m)^ +CONSTRAINT [^\\s]+ FOREIGN KEY .*\\R","")
                        .replaceAll("CONSTRAINT [^\\s]+ CHECK ","CHECK ")
                        .replaceAll(",\\s*\\) ENGINE","\n) ENGINE");
                assertTrue(definition.startsWith("CREATE TEMPORARY TABLE ") && !definition.contains(";") && !definition.contains("FOREIGN KEY"));
                jdbc.execute(definition);
            }
        }
        for (String name:List.of("kb_question","kb_search_document","kb_question_content","kb_question_content_revision",
                                  "kb_kp","kb_kp_alias","kb_method_alias","kb_method","kb_method_revision")) {
            try (var stmt=c.createStatement(); var rs=stmt.executeQuery("SHOW CREATE TABLE "+name)) {
                assertTrue(rs.next() && rs.getString(2).startsWith("CREATE TEMPORARY TABLE "));
            }
        }
    }

    private static void seed(JdbcTemplate jdbc) {
        String json="{\"items\":[{\"key\":\"P1\"},{\"key\":\"P2\"}]}";
        jdbc.update("""
            INSERT INTO kb_question VALUES
            (1,1,'<p>圆规</p><div data-kb-role="group"><div data-item-key="P1">线段从短到长排序</div>
            <div data-item-key="P2">开口</div></div>',?,'READY','EXERCISE'),
            (2,1,'<img src="kb-asset:123">',NULL,'READY','EXERCISE')
            """,json);
        jdbc.update("INSERT INTO kb_question_content VALUES(1,1,5,NULL)");
        jdbc.update("INSERT INTO kb_question_content_revision VALUES(5,1,?),(6,1,?)",json,json);
        jdbc.update("INSERT INTO kb_kp VALUES(1,'MATH',1,'线段比较','作图')");
        jdbc.update("INSERT INTO kb_method(id,method_code,subject,status,create_by) VALUES(1,'EQ','MATH','ACTIVE','admin-test')");
        jdbc.update("INSERT INTO kb_method_revision(method_id,definition_version,name,applies_when,reasoning,evidence_ref,review_status,create_by) VALUES(1,1,'移多补少','比较','均分','test','VERIFIED','admin-test')");
        jdbc.update("""
            INSERT INTO kb_method_alias(method_id,subject,original_text,normalized_text,alias_kind,evidence_ref,status,create_by) VALUES
            (1,'MATH','匀一匀','匀一匀','SPOKEN','test','VERIFIED','admin-test'),
            (1,'MATH','无法确认','无法确认','SPOKEN','test','PENDING','admin-test')
            """);
    }
}
