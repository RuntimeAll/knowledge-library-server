package com.ruoyi.knowledge.search;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.domain.KbQuestion;
import com.ruoyi.knowledge.html.KbHtmlCodec;
import com.ruoyi.knowledge.importing.KbCurrentPartProjection;
import com.ruoyi.knowledge.importing.mapper.QuestionSharedContentMapper;
import com.ruoyi.knowledge.review.KbReviewService;
import com.ruoyi.knowledge.review.ReviewModels.Readiness;
import com.ruoyi.knowledge.search.index.SearchIndex;
import com.ruoyi.knowledge.service.IKbQuestionService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.io.DataInputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Explicit opt-in, isolated MySQL only. No connector or service starts automatically. */
@EnabledIfSystemProperty(named="kb.search.qa", matches="no228-local")
class FindServiceIndependentTest {
    static final String URL="jdbc:mysql://127.0.0.1:23308/kb_development?autoReconnect=false&allowMultiQueries=false&connectTimeout=3000&socketTimeout=10000";
    static final List<String> COPIES=List.of("kb_kp_alias","kb_method_alias","kb_method","kb_method_revision",
            "kb_question_part_kp","kb_question_solution","kb_question_solution_method");
    private static String field(DataInputStream in) throws Exception {
        int size=in.readInt();
        assertTrue(size>0 && size<=1024);
        var bytes=in.readNBytes(size);
        try {assertEquals(size,bytes.length);return new String(bytes,StandardCharsets.UTF_8);}
        finally {Arrays.fill(bytes,(byte)0);}
    }

    @Test void isolatedServiceAndEvidence() throws Exception {
        var in=new DataInputStream(System.in);
        assertEquals(228_023_308,in.readInt());
        String uuid=field(in);
        try(var c=DriverManager.getConnection(URL,"kb_developer",field(in))) {
            var source=new SingleConnectionDataSource(c,true);
            var db=new JdbcTemplate(source);
            db.setQueryTimeout(3);
            assertEquals(Boolean.TRUE,db.queryForObject("""
                SELECT DATABASE()='kb_development' AND @@port=23308 AND @@server_uuid=?
                  AND SUBSTRING_INDEX(CURRENT_USER(),'@',1)='kb_developer'
                """,Boolean.class,uuid));
            for(String name:COPIES) {assertTrue(shape(c,name).startsWith("CREATE TABLE "));}
            for(String name:List.of("kb_question_selection","kb_search_document")) {assertTrue(shape(c,name).startsWith("CREATE TABLE "));}
            var syntax=new FindAliases(source);
            assertTrue(syntax.options("METHOD","QA_228","isolated_empty_228").isEmpty());
            assertTrue(syntax.choices("QA_228","isolated_empty_228","").isEmpty());
            assertTrue(new FindEvidence(source).read(Long.MAX_VALUE,"P1","QA_228",List.of()).paths().isEmpty());
            System.out.println("QA228 nine_schema_present native_sql_empty_ok");
            for(String name:COPIES) {
                String ddl=shape(c,name).replaceFirst("^CREATE TABLE ","CREATE TEMPORARY TABLE ")
                    .replaceAll("(?m)^ +CONSTRAINT [^\\s]+ FOREIGN KEY .*\\R","")
                    .replaceAll("CONSTRAINT [^\\s]+ CHECK ","CHECK ")
                    .replaceAll(",\\s*\\) ENGINE","\n) ENGINE");
                assertTrue(ddl.startsWith("CREATE TEMPORARY TABLE ") && !ddl.contains("FOREIGN KEY") && !ddl.contains(";"));
                db.execute(ddl);
            }
            db.execute("CREATE TEMPORARY TABLE kb_kp(id BIGINT PRIMARY KEY,subject VARCHAR(40),name VARCHAR(100)) ENGINE=InnoDB");
            db.execute("CREATE TEMPORARY TABLE kb_question_content(id BIGINT PRIMARY KEY,public_question_id BIGINT,current_revision_id BIGINT) ENGINE=InnoDB");
            db.execute("CREATE TEMPORARY TABLE kb_question_content_revision(id BIGINT PRIMARY KEY,content_id BIGINT) ENGINE=InnoDB");
            temporary(c,"kb_question_content_revision");
            for(String name:COPIES) {temporary(c,name);}
            temporary(c,"kb_kp");
            temporary(c,"kb_question_content");
            c.setAutoCommit(false);
            try {
                seed(db);
                var aliases=new FindAliases(source);
                var evidence=new FindEvidence(source);
                checkAliases(db,aliases);
                checkMethods(db,aliases,evidence);
            } finally { c.rollback(); }
            for(String name:COPIES) {assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM "+name,Integer.class));}
            for(String name:List.of("kb_kp","kb_question_content","kb_question_content_revision")) {assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM "+name,Integer.class));}
            System.out.println("QA228 rollback_empty_ok");
        }
    }

    private static String shape(Connection c,String name) throws Exception {
        try(var stmt=c.createStatement();var rs=stmt.executeQuery("SHOW CREATE TABLE "+name)) {
            assertTrue(rs.next());
            return rs.getString(2);
        }
    }
    private static void temporary(Connection c,String name) throws Exception {
        assertTrue(shape(c,name).startsWith("CREATE TEMPORARY TABLE "));
    }

    private static void seed(JdbcTemplate db) {
        db.update("INSERT INTO kb_kp VALUES(18,'MATH','线段比较'),(19,'MATH','开口'),(20,'SCIENCE','线段比较')");
        db.update("INSERT INTO kb_question_content VALUES(20,9,44)");
        db.update("INSERT INTO kb_question_content_revision VALUES(43,20),(44,20)");
        db.update("""
          INSERT INTO kb_question_part_kp(revision_id,part_key,kp_id,role,evidence_ref,create_by) VALUES
            (44,'P1',19,'PRIMARY','fixture','qa'),(44,'P2',18,'PRIMARY','fixture','qa')
          """);
        db.update("""
          INSERT INTO kb_method(id,method_code,subject,status,create_by) VALUES
            (1,'PAIR','MATH','ACTIVE','qa'),(2,'CHECK','MATH','ACTIVE','qa'),(3,'COMMON_LINE','MATH','ACTIVE','qa')
          """);
        db.update("""
          INSERT INTO kb_method_revision(method_id,definition_version,name,applies_when,reasoning,evidence_ref,review_status,create_by)
          VALUES (1,1,'逐对比较','长度','逐对','fixture','VERIFIED','qa'),
                 (1,2,'新版待审','长度','逐对','fixture','PENDING','qa'),
                 (2,1,'验算','数值','验算','fixture','VERIFIED','qa'),
                 (3,1,'画公共比较线','长度','同一起点','fixture','VERIFIED','qa')
          """);
        db.update("""
          INSERT INTO kb_question_solution(id,revision_id,part_key,solution_key,solution_version,steps_json,
            conclusion,evidence_ref,review_status,review_ref,create_by) VALUES
          (1,44,'P2','A',1,'["使用圆规逐对比较"]','内部结论','fixture','VERIFIED','proof','qa'),
          (2,44,'P2','B',1,'["画公共比较线"]','内部结论','fixture','VERIFIED','proof','qa'),
          (3,44,'P1','C',1,'["其他问"]','其他问','fixture','VERIFIED','proof','qa'),
          (4,43,'P2','D',1,'["旧版本"]','旧版本','fixture','VERIFIED','proof','qa')
          """);
        db.update("""
          INSERT INTO kb_question_solution_method(solution_revision_id,seq,method_id,definition_version,role,step_ref)
          VALUES (1,1,1,1,'MAIN','1'),(1,2,2,1,'AUX','2'),(2,1,3,1,'MAIN','1'),
                 (3,1,2,1,'MAIN','1'),(4,1,2,1,'MAIN','1')
          """);
    }

    private static Map<String,Object> word(String type,String target,String term,String kind,String scope) {
        return Map.of("type",type,"targetId",target,"subject","MATH","word",term,"kind",kind,"scope",scope,"source","fixture");
    }
    private static void checkAliases(JdbcTemplate db,FindAliases aliases) {
        assertEquals("18",aliases.options("KP","MATH","线段比较").get(0).id());
        assertEquals("逐对比较",aliases.options("METHOD","MATH","PAIR").get(0).name());
        assertTrue(aliases.options("METHOD","MATH","新版待审").isEmpty());
        assertEquals("1",aliases.options("METHOD","MATH","逐对比较").get(0).id());
        assertTrue(aliases.options("METHOD","MATH","pair").isEmpty());
        var kp=word("KP","18","小尺比比","SPOKEN","");
        var method=word("METHOD","1","小尺比比","TEXTBOOK","");
        var receipt=aliases.add(kp,"qa");
        assertEquals("PENDING",receipt.status());
        assertEquals(receipt,aliases.add(kp,"qa"));
        assertTrue(aliases.choices("MATH","小尺比比","").isEmpty());
        assertThrows(ServiceException.class,()->aliases.retire("KP",receipt.id(),"other"));
        assertThrows(ServiceException.class,()->aliases.add(word("KP","20","跨学科","SPOKEN",""),"qa"));
        assertThrows(ServiceException.class,()->aliases.add(word("KP","18","LS2","OLD_CODE",""),"qa"));
        var retired=aliases.add(word("METHOD","1","待撤回","OLD_NAME",""),"qa");
        assertEquals("RETIRED",aliases.retire("METHOD",retired.id(),"qa").status());
        assertEquals("RETIRED",aliases.retire("METHOD",retired.id(),"qa").status());
        assertEquals("PENDING",aliases.add(method,"qa").status());
        aliases.add(word("KP","18","LS2","OLD_CODE","三上"),"qa");
        db.update("UPDATE kb_kp_alias SET status='VERIFIED' WHERE status='PENDING'");
        db.update("UPDATE kb_method_alias SET status='VERIFIED' WHERE status='PENDING'");
        assertEquals(2,aliases.choices("MATH","小尺比比","").size());
        assertEquals(1,aliases.choices("MATH","LS2","三上").size());
        assertTrue(aliases.choices("MATH","LS2","四下").isEmpty());
        assertTrue(aliases.choices("MATH","LS20","三上").isEmpty());
        assertTrue(aliases.choices("SCIENCE","小尺比比","").isEmpty());
        assertThrows(ServiceException.class,()->aliases.retire("KP",receipt.id(),"qa"));
        System.out.println("QA228 alias_pending_replay_ownership_scope_ambiguity_ok");
    }

    private static void checkMethods(JdbcTemplate db,FindAliases aliases,FindEvidence evidence) {
        var facts=evidence.read(44L,"P2","MATH",List.of(19L));
        assertEquals(Set.of(18L),facts.points());
        assertEquals(2,facts.paths().size());
        assertEquals(List.of("逐对比较","验算"),facts.paths().get(0).summary().methods());
        assertEquals("AUX",facts.paths().get(0).summary().methodEvidence().get(1).role());
        assertEquals(List.of(9L),evidence.connected("METHOD","PAIR","MATH"));
        assertEquals(List.of(9L),evidence.connected("KP","18","MATH"));
        assertTrue(evidence.read(44L,"P2","SCIENCE",List.of()).paths().isEmpty());
        System.out.println("QA228 evidence_same_revision_part_role_cross_subject_ok");

        var q=new KbQuestion();
        var common="<p>三条线段</p>";
        var p1="<p>先记下圆规的开口。</p>";
        var p2="<p>根据上一问，把 AB、CD、EF 从短到长排序。</p>";
        String hash="b".repeat(64);
        q.setId(9L);q.setRowVersion(7L);q.setContentRevisionId(44L);q.setContentHash(hash);
        q.setSubject("MATH");q.setStatus("READY");q.setKpIds(List.of(19L));
        q.setStemHtml(common+"<div data-kb-role=\"group\" data-columns=\"1\">"
                +"<div data-item-key=\"P1\">"+p1+"</div><div data-item-key=\"P2\">"+p2+"</div></div>");
        q.setV2RecordJson(JSON.toJSONString(JSONObject.of("stemHtml",common,"items",List.of(
                JSONObject.of("key","P1","stemHtml",p1,"answerHtml","内部结论"),
                JSONObject.of("key","P2","stemHtml",p2,"answerHtml","内部结论")))));
        var shared=mock(QuestionSharedContentMapper.class);
        when(shared.publicHead(9L)).thenReturn(new QuestionSharedContentMapper.Head(20,44L,"other",null,null,null));
        when(shared.revision(20,44)).thenReturn(q.getV2RecordJson());
        var projection=new KbCurrentPartProjection(shared,new KbHtmlCodec());
        var questions=mock(IKbQuestionService.class);
        when(questions.get(9L)).thenReturn(q);
        when(questions.list(any())).thenReturn(List.of(q));
        var review=mock(KbReviewService.class);
        when(review.finderQuestions(List.of(9L))).thenReturn(Map.of(9L,q));
        when(review.readiness(9L)).thenReturn(new Readiness("9","7","READY",true,false,"P",List.of(),null,null,hash,null));
        var index=mock(SearchIndex.class);
        when(index.recall(anyString(),anyInt())).thenReturn(new SearchIndex.Recall(
            List.of(new SearchIndex.Hit(9L,"P2","r:43","VECTOR",0.99)),List.of("VECTOR_TIMEOUT"),false));
        var finder=new QuestionFinder(aliases,new FindQuestionBody(questions,projection,review,evidence),
                new FindPool(questions,index,evidence,aliases),evidence);
        Map<String,Object> two=Map.of("text","排序，两种解法","filters",Map.of("subject","MATH","knowledgePointIds",List.of("18")));
        var result=finder.find(two);
        assertEquals(1,result.count(),result.toString());
        var hit=result.results().get(0);
        assertEquals("P2",hit.partKey());
        assertEquals(List.of("P1"),hit.requiresPartKeys());
        assertEquals(2,hit.solutions().size());
        assertFalse(hit.channels().contains("VECTOR"));
        assertTrue(result.gaps().stream().anyMatch(g->g.contains("超时")));
        var detail=(FindQuestionBody.Detail)finder.detail(Map.of("questionId","9","rowVersion","7","contentRevisionId","44",
                "contentHash",hash,"partKey","P2","requiresPartKeys",List.of("P1")));
        assertTrue(detail.stemHtml().contains("圆规的开口"));
        assertTrue(detail.partHtml().contains("EF"));
        assertFalse(detail.toString().contains("内部结论"));
        assertThrows(ServiceException.class,()->finder.detail(Map.of("questionId","9","rowVersion","7","contentRevisionId","44",
                "contentHash",hash,"partKey","P2")));
        assertEquals(0,finder.find(Map.of("text","排序","filters",Map.of("subject","MATH","methodCode","CHECK","methodRole","MAIN"))).count());
        assertEquals(1,finder.find(Map.of("text","排序","filters",Map.of("subject","MATH","methodCode","CHECK","methodRole","AUX"))).count());
        assertEquals(2,finder.find(Map.of("text","小尺比比","filters",Map.of("subject","MATH"))).choices().size());
        assertEquals(1,finder.find(Map.of("text","小尺比比","aliasTarget","METHOD:1","filters",Map.of("subject","MATH"))).count());
        db.update("""
            INSERT INTO kb_question_solution(id,revision_id,part_key,solution_key,solution_version,steps_json,
            conclusion,evidence_ref,review_status,review_ref,create_by)
            VALUES (5,44,'P2','A',2,'["撤回"]','内部结论','fixture','WITHDRAWN','proof','qa')
            """);
        assertTrue(evidence.read(44L,"P2","MATH",List.of()).withdrawn());
        assertEquals(0,finder.find(two).count());
        db.update("UPDATE kb_method_revision SET review_status='WITHDRAWN' WHERE method_id=3");
        assertTrue(evidence.read(44L,"P2","MATH",List.of()).paths().isEmpty());
        assertEquals(0,finder.find(two).count());
        db.update("UPDATE kb_method SET status='RETIRED' WHERE id=1");
        assertThrows(ServiceException.class,()->finder.find(Map.of("text","小尺比比","aliasTarget","METHOD:1","filters",Map.of("subject","MATH"))));
        when(review.finderQuestions(List.of(9L))).thenReturn(Map.of());
        when(review.readiness(9L)).thenReturn(new Readiness("9","7","READY",false,false,"P",List.of(),null,null,hash,null));
        assertEquals(0,finder.find(Map.of("text","排序")).count());
        System.out.println("QA228 service_projection_dependency_readiness_withdrawal_stale_index_ok");
    }
}
