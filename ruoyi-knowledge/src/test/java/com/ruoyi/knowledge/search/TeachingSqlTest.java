package com.ruoyi.knowledge.search;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.domain.KbQuestion;
import com.ruoyi.knowledge.search.index.SearchIndex;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.io.DataInputStream;
import java.nio.charset.StandardCharsets;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@EnabledIfSystemProperty(named="kb.teaching.fixture",matches="isolated-no229")
class TeachingSqlTest {
    private static final String URL="jdbc:mysql://127.0.0.1:23308/%s?autoReconnect=false&allowMultiQueries=false&connectTimeout=3000&socketTimeout=10000";

    @Test void flow() throws Exception {
        var input=new DataInputStream(System.in);
        assertEquals(229_023_308,input.readInt());
        String uuid=read(input);
        String marker=System.getenv("KB_TEACHING_TEST_MARKER");
        assertTrue(marker!=null && marker.matches("[0-9a-f]{32}"), "Require a disposable teaching schema");
        String schema="kb_teaching_"+marker;
        try (var conn=DriverManager.getConnection(URL.formatted(schema),"kb_teaching_fixture",read(input))) {
            var ds=new SingleConnectionDataSource(conn,true);
            var jdbc=new JdbcTemplate(ds);
            jdbc.setQueryTimeout(3);
            assertEquals(Boolean.TRUE,jdbc.queryForObject("""
                SELECT DATABASE()=? AND @@port=23308 AND @@server_uuid=?
                AND CURRENT_USER()='kb_teaching_fixture@127.0.0.1'
                """,Boolean.class,schema,uuid));
            assertEquals(marker,jdbc.queryForObject("SELECT run_id FROM test_teaching_run",String.class));
            // MySQL cannot reopen a temporary table in the self-correlated method revision query.
            // Keep both sides of the method FK on empty transactional tables in this disposable schema.
            assertEquals(2,jdbc.queryForObject("""
                SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE()
                AND table_name IN ('kb_method','kb_method_revision') AND table_type='BASE TABLE' AND engine='InnoDB'
                """,Integer.class));
            assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM kb_method",Integer.class));
            assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM kb_method_revision",Integer.class));
            jdbc.execute("CREATE TEMPORARY TABLE kb_question(id BIGINT PRIMARY KEY,row_version BIGINT) ENGINE=InnoDB");
            jdbc.execute("CREATE TEMPORARY TABLE kb_kp(id BIGINT PRIMARY KEY,subject VARCHAR(40),name VARCHAR(40),row_version BIGINT NOT NULL DEFAULT 0) ENGINE=InnoDB");
            for (String name:List.of("kb_kp_alias","kb_method_alias","kb_question_part_kp")) {
                try (var stmt=conn.createStatement();var rs=stmt.executeQuery("SHOW CREATE TABLE "+name)) {
                    assertTrue(rs.next());
                    String definition=rs.getString(2).replaceFirst("^CREATE TABLE ","CREATE TEMPORARY TABLE ")
                            .replaceAll("(?m)^ +CONSTRAINT [^\\s]+ FOREIGN KEY .*\\R","")
                            .replaceAll("CONSTRAINT [^\\s]+ CHECK ","CHECK ")
                            .replaceAll(",\\s*\\) ENGINE","\n) ENGINE");
                    assertTrue(definition.startsWith("CREATE TEMPORARY TABLE ") && !definition.contains(";") && !definition.contains("FOREIGN KEY"));
                    jdbc.execute(definition);
                }
            }
            for (String table:List.of("kb_kp_alias","kb_method_alias","kb_question_part_kp","kb_question","kb_kp")) {
                try (var stmt=conn.createStatement();var rs=stmt.executeQuery("SHOW CREATE TABLE "+table)) {
                    assertTrue(rs.next() && rs.getString(2).startsWith("CREATE TEMPORARY TABLE "));
                }
            }
            var signals=new ArrayList<Object>();
            var projection=mock(FindQuestionBody.class);
            var service=new TeachingEvidence(ds,projection,signals::add);
            var tx=new TransactionTemplate(new DataSourceTransactionManager(ds));
            tx.executeWithoutResult(status->{
                status.setRollbackOnly();
                method(service,new FindAliases(ds));
                point(jdbc,projection,service);
                assertEquals(List.of("METHOD","METHOD","QUESTION"),
                        signals.stream().map(s->((SearchIndex.Changed)s).kind()).toList());
            });
            assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM kb_method",Integer.class));
            assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM kb_method_revision",Integer.class));
        }
    }

    private static void method(TeachingEvidence service,FindAliases aliases) {
        var input=new HashMap<String,Object>(Map.of("methodCode","MATH_DIFF","name","先比再分","subject","MATH",
                "appliesWhen","两组人数相同","reasoning","差除以人数","boundaryNote","人数不同不可直接除",
                "expectedDefinitionVersion",0,"evidenceRef","local-solve"));
        var first=service.propose(input,"writer");
        assertTrue(service.propose(input,"writer").reused());
        assertTrue(service.methods("MATH","先比").isEmpty());
        input.put("name","不同的方法");
        assertThrows(ServiceException.class,()->service.propose(input,"writer"));
        Map<String,Object> approval=Map.of("decision","VERIFIED","definitionVersion",1,"reviewRef","second");
        assertThrows(ServiceException.class,()->service.review(first.id(),approval,"writer"));
        service.review(first.id(),approval,"second");
        assertTrue(service.review(first.id(),approval,"second").reused());
        assertEquals("先比再分",service.methods("MATH","先比").get(0).name());
        assertTrue(service.methods("SCIENCE","MATH_DIFF").isEmpty());
        input.put("expectedDefinitionVersion",1);
        service.propose(input,"writer");
        assertEquals(1,service.methods("MATH","MATH_DIFF").get(0).definitionVersion());
        assertThrows(ServiceException.class,()->service.review(first.id(),approval,"second"));
        var candidate=aliases.add(Map.of("type","METHOD","targetId",first.id(),"subject","MATH",
                "word","先比后分","kind","SPOKEN","source","local"),"writer");
        assertTrue(aliases.choices("MATH","先比后分","").isEmpty());
        Map<String,Object> review=Map.of("targetId",first.id(),"subject","MATH","word","先比后分",
                "decision","VERIFIED","reviewRef","local-other");
        assertThrows(ServiceException.class,()->service.alias("METHOD",candidate.id(),review,"writer"));
        service.alias("METHOD",candidate.id(),review,"second");
        assertTrue(service.alias("METHOD",candidate.id(),review,"second").reused());
        assertEquals(1,aliases.choices("MATH","先比后分","").size());
    }

    private static void point(JdbcTemplate db,FindQuestionBody projection,TeachingEvidence service) {
        db.update("INSERT INTO kb_question VALUES(1,2)");
        db.update("INSERT INTO kb_kp(id,subject) VALUES(1,'MATH'),(2,'MATH'),(3,'SCIENCE')");
        Map<String,Object> pin=Map.of("questionId","1","rowVersion","2","contentRevisionId","22",
                "partKey","b","contentHash","b".repeat(64),"requiresPartKeys",List.of());
        var q=new KbQuestion();
        q.setSubject("MATH");
        when(projection.pinned(pin,true)).thenReturn(q);
        var link=new HashMap<String,Object>(Map.of("pin",pin,"kpId","1","role","PRIMARY","evidenceRef","source"));
        when(projection.parts(q)).thenReturn(List.of(new FindQuestionBody.Piece("b",2,"","正文",List.of("a"))));
        assertThrows(ServiceException.class,()->service.link(link,"teacher"));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM kb_question_part_kp",Integer.class));
        when(projection.parts(q)).thenReturn(List.of(new FindQuestionBody.Piece("b",2,"","正文",List.of())));
        assertEquals(false,service.link(link,"teacher").get("reused"));
        assertEquals(true,service.link(link,"teacher").get("reused"));
        for (String id:List.of("2","3")) {
            link.put("kpId",id);
            assertThrows(ServiceException.class,()->service.link(link,"teacher"));
        }
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM kb_question_part_kp",Integer.class));
    }

    private static String read(DataInputStream in) throws Exception {
        int n=in.readInt();
        if (n<=0 || n>1024) { throw new IllegalStateException("invalid input"); }
        byte[] bytes=in.readNBytes(n);
        try { return new String(bytes,StandardCharsets.UTF_8); }
        finally { Arrays.fill(bytes,(byte)0); }
    }
}
