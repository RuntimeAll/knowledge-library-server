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
import com.ruoyi.knowledge.solution.ImpactQueries;
import com.ruoyi.knowledge.solution.RevisionImpact;
import com.ruoyi.knowledge.solution.SolutionContract.Actor;
import com.ruoyi.knowledge.solution.SolutionContract.Link;
import com.ruoyi.knowledge.solution.SolutionContract.Pin;
import com.ruoyi.knowledge.solution.SolutionContract.Review;
import com.ruoyi.knowledge.solution.SolutionContract.Save;
import com.ruoyi.knowledge.solution.SolutionContract.Step;
import com.ruoyi.knowledge.solution.SolutionLedger;
import com.ruoyi.knowledge.solution.SolutionService;
import java.io.DataInputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** One opt-in loopback connection. All test writes are to verified, session-local temporary tables. */
@EnabledIfSystemProperty(named = "kb.solution.fixture", matches = "isolated-no229")
class SolutionSqlTest {
    private static final String URL = "jdbc:mysql://127.0.0.1:23308/kb_development"
            + "?autoReconnect=false&allowMultiQueries=false&connectTimeout=3000&socketTimeout=10000";
    private static final String HASH = "a".repeat(64);
    private static final Actor WRITER = new Actor(11, "writer", true, true, false);
    private static final Actor REVIEWER = new Actor(22, "reviewer", false, true, false);
    private static final Pin A = new Pin("9", "7", "44", HASH, "P1", List.of());
    private static final Pin B = new Pin("9", "7", "44", HASH, "P2", List.of("P1"));
    private static final Pin WHOLE = new Pin("9", "7", "44", HASH, "", List.of());
    private final IKbQuestionService questions = mock(IKbQuestionService.class);
    private final SearchIndex index = mock(SearchIndex.class);
    private JdbcTemplate db;
    private TransactionTemplate tx;
    private SolutionService service;
    private RevisionImpact impacts;
    private FindEvidence evidence;

    @Test
    void localLedgerSearchAndImpact() throws Exception {
        var input = new DataInputStream(System.in);
        assertEquals(229_023_308, input.readInt());
        String uuid = field(input);
        try (var conn = DriverManager.getConnection(URL, "kb_developer", field(input))) {
            var ds = new SingleConnectionDataSource(conn, true);
            db = new JdbcTemplate(ds);
            db.setQueryTimeout(3);
            assertEquals(Boolean.TRUE, db.queryForObject("""
                    SELECT DATABASE()='kb_development' AND @@port=23308 AND @@server_uuid=?
                     AND SUBSTRING_INDEX(CURRENT_USER(),'@',1)='kb_developer'
                    """, Boolean.class, uuid));
            fixture(conn);
            tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
            evidence = new FindEvidence(ds);
            var projection = projection();
            var review = mock(KbReviewService.class);
            when(review.readiness(9L)).thenReturn(new Readiness("9", "7", "READY", true, false, "P",
                    List.of(), null, null, HASH, null));
            var finder = new QuestionFinder(null, new FindQuestionBody(questions, projection, review, evidence),
                    null, evidence);
            service = new SolutionService(new SolutionLedger(ds), finder, index);
            impacts = new RevisionImpact(questions, projection, new ImpactQueries(ds));
            answerWorkflow();
            impactWorkflow();
        }
    }

    private void fixture(Connection conn) throws Exception {
        var tables = new ArrayList<String>();
        for (String table : List.of("kb_method", "kb_method_revision", "kb_question_part_kp",
                "kb_question_solution", "kb_question_solution_method")) {
            try (var s = conn.createStatement(); var rows = s.executeQuery("SHOW CREATE TABLE " + table)) {
                assertTrue(rows.next());
                String ddl = rows.getString(2).replaceFirst("^CREATE TABLE ", "CREATE TEMPORARY TABLE ")
                        .replaceAll("(?m)^ +CONSTRAINT [^\\s]+ FOREIGN KEY .*\\R", "")
                        .replaceAll("CONSTRAINT [^\\s]+ CHECK ", "CHECK ")
                        .replaceAll(",\\s*\\) ENGINE", "\n) ENGINE");
                assertTrue(ddl.startsWith("CREATE TEMPORARY TABLE ") && !ddl.contains(";") && !ddl.contains("FOREIGN KEY"));
                db.execute(ddl);
                tables.add(table);
            }
        }
        for (String projection : List.of("kb_question id,row_version,subject,status",
                "kb_question_content id,public_question_id,current_revision_id",
                "kb_question_content_revision id,content_id", "kb_question_derivation parent_question_id,child_question_id",
                "kb_material_item material_id,question_id", "kb_material_version material_id,structure_version,structure_json",
                "kb_render_job id,actor_user_id",
                "kb_render_job_item job_id,seq,question_id,question_row_version,snapshot_json",
                "kb_product id,render_job_id", "kb_product_question product_id,seq,question_id,question_row_version,stem_hash,item_locator",
                "kb_product_work_member id,version_id,product_id", "kb_product_work_version id,work_id,state",
                "kb_product_work id")) {
            var parts = projection.split(" ");
            db.execute("CREATE TEMPORARY TABLE " + parts[0] + " AS SELECT " + parts[1] + " FROM " + parts[0] + " WHERE FALSE");
            tables.add(parts[0]);
        }
        for (String table : tables) {
            try (var s = conn.createStatement(); var rows = s.executeQuery("SHOW CREATE TABLE " + table)) {
                assertTrue(rows.next() && rows.getString(2).startsWith("CREATE TEMPORARY TABLE "));
            }
        }
        db.update("INSERT INTO kb_question VALUES (9,7,'MATH','READY'), (10,1,'MATH','DRAFT')");
        db.update("INSERT INTO kb_question_content VALUES (20,9,44)");
        db.update("INSERT INTO kb_question_content_revision VALUES (44,20)");
        db.update("""
                INSERT INTO kb_method(id,method_code,subject,status,create_by) VALUES
                (1,'PAIR','MATH','ACTIVE','qa'),(2,'OTHER','MATH','ACTIVE','qa'),(3,'SCI','SCIENCE','ACTIVE','qa')
                """);
        db.update("""
                INSERT INTO kb_method_revision(method_id,definition_version,name,applies_when,reasoning,evidence_ref,
                    review_status,create_by) VALUES
                (1,1,'先分再比','人数相同','逐一','fixture','VERIFIED','qa'),
                (1,2,'待核','条件','计算','fixture','PENDING','qa'),
                (2,1,'先比再分','人数相同','先比','fixture','VERIFIED','qa'),
                (3,1,'科学方法','温度','测量','fixture','VERIFIED','qa')
                """);
    }

    private KbCurrentPartProjection projection() {
        var q = new KbQuestion();
        String common = "<p>两组人数相等。</p>";
        String a = "<p>先比较两组。</p>";
        String b = "<p>根据上一问，求每人相差几支。</p>";
        q.setId(9L);
        q.setRowVersion(7L);
        q.setContentRevisionId(44L);
        q.setContentHash(HASH);
        q.setSubject("MATH");
        q.setStatus("READY");
        q.setKpIds(List.of());
        q.setStemHtml(common + "<div data-kb-role=\"group\" data-columns=\"1\">"
                + "<div data-item-key=\"P1\">" + a + "</div><div data-item-key=\"P2\">" + b + "</div></div>");
        q.setV2RecordJson(JSON.toJSONString(JSONObject.of("stemHtml", common, "items", List.of(
                JSONObject.of("key", "P1", "stemHtml", a, "answerHtml", "不外显"),
                JSONObject.of("key", "P2", "stemHtml", b, "answerHtml", "不外显")))));
        var shared = mock(QuestionSharedContentMapper.class);
        when(shared.publicHead(9L)).thenReturn(new QuestionSharedContentMapper.Head(20, 44L, "other", null, null, null));
        when(shared.revision(20, 44)).thenReturn(q.getV2RecordJson());
        when(questions.get(9L)).thenReturn(q);
        when(questions.list(any())).thenReturn(List.of(q));
        return new KbCurrentPartProjection(shared, new KbHtmlCodec());
    }

    private static Save submission(Pin pin, String path, int expected, String method, int definition) {
        return new Save(pin, path, expected, List.of(new Step("s1", "人数相同，逐一验算 " + path)),
                "已核算", "fixture/check/" + path, method == null ? List.of()
                : List.of(new Link(method, definition, "MAIN", "s1")), List.of());
    }

    private long save(Save input) {
        var result = tx.execute(status -> service.save(9L, input, WRITER));
        return Long.parseLong(result.solution().solutionId());
    }

    private void approve(long id, Pin pin, String path, String decision) {
        var review = new Review(pin, path, 1, decision, "independent/" + id);
        var result = tx.execute(status -> service.review(9, id, review, REVIEWER));
        assertEquals(decision, result.solution().reviewStatus());
    }

    private void answerWorkflow() {
        Save first = submission(A, "first", 0, "1", 1);
        tx.executeWithoutResult(status -> {
            service.save(9, first, WRITER);
            status.setRollbackOnly();
        });
        verify(index, never()).changed(any());
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM kb_question_solution_method", Integer.class));
        assertEquals("EMPTY", service.read(9, A, WRITER).status());
        long one = save(first);
        verify(index).changed(new SearchIndex.Changed("QUESTION", 9L));
        assertTrue(tx.execute(status -> service.save(9, first, WRITER)).reused());
        assertThrows(ServiceException.class, () -> save(submission(A, "first", 0, "2", 1)));
        var self = new Review(A, "first", 1, "VERIFIED", "self");
        assertThrows(ServiceException.class, () -> tx.execute(s -> service.review(9, one, self, WRITER)));
        assertThrows(ServiceException.class, () -> save(submission(A, "science", 0, "3", 1)));
        assertThrows(ServiceException.class, () -> save(submission(A, "newer", 0, "1", 2)));
        assertThrows(ServiceException.class, () -> service.read(9, new Pin("9","7","44",HASH,"P2",List.of()), WRITER));
        approve(one, A, "first", "VERIFIED");
        approve(one, A, "first", "VERIFIED");
        long two = save(submission(B, "second", 0, "1", 1));
        approve(two, B, "second", "VERIFIED");
        long three = save(submission(B, "third", 0, "2", 1));
        approve(three, B, "third", "VERIFIED");
        assertEquals(2, paths());
        approve(two, B, "second", "WITHDRAWN");
        assertEquals(1, paths());
        long conflict = save(submission(B, "fourth", 0, null, 1));
        assertThrows(ServiceException.class, () -> approve(conflict, B, "fourth", "VERIFIED"));
        approve(conflict, B, "fourth", "CONFLICT");
        assertEquals(0, paths());
        assertEquals(1, evidence.read(44L, "P1", "MATH", List.of()).paths().size());
        save(submission(B, "fourth", 1, null, 1));
        assertEquals(1, paths());
        approve(one, A, "first", "WITHDRAWN");
        assertEquals(0, paths());
        assertTrue(service.read(9, B, WRITER).gaps().contains("DEPENDENCY_BLOCKED"));
        assertThrows(ServiceException.class, () -> approve(conflict, B, "fourth", "CONFLICT"));
    }

    private int paths() { return evidence.read(44L, "P2", "MATH", List.of(), List.of("P1")).paths().size(); }

    private void impactWorkflow() {
        db.update("INSERT INTO kb_question_derivation VALUES(9,10)");
        assertEquals("10", impacts.read(9, WHOLE, "CHILD", 1, 5, WRITER, true).items().get(0).objectId());
        db.update("INSERT INTO kb_material_item VALUES(144,9)");
        db.update("INSERT INTO kb_material_version VALUES(144,1,?)", paper());
        var paper = impacts.read(9, WHOLE, "PAPER", 1, 1, WRITER, true);
        assertTrue(paper.hasMore());
        assertEquals(24, paper.items().get(0).position());
        assertEquals(25, impacts.read(9, WHOLE, "PAPER", 2, 1, WRITER, true).items().get(0).position());
        db.update("INSERT INTO kb_render_job VALUES(7,11),(8,22)");
        String snapshot = """
                {"approvalEvidence":{"questionId":"9","rowVersion":"7","contentHash":"%s"},
                 "question":{"id":"9","rowVersion":"7","contentRevisionId":"44","stemHash":"%s"}}
                """.formatted(HASH, HASH);
        db.update("INSERT INTO kb_render_job_item VALUES(7,1,9,7,?),(8,1,9,7,?)", snapshot, snapshot);
        var render = impacts.read(9, WHOLE, "RENDER", 1, 10, WRITER, true);
        assertEquals(1, render.items().size());
        assertEquals("7", render.items().get(0).objectId());
        assertEquals("AFFECTED", render.items().get(0).status());
        assertEquals("UNVERIFIED", impacts.read(9, A, "RENDER", 1, 10, WRITER, true).items().get(0).status());
        db.update("INSERT INTO kb_product VALUES(55,7)");
        db.update("INSERT INTO kb_product_work VALUES(61)");
        db.update("INSERT INTO kb_product_work_version VALUES(71,61,'READY')");
        db.update("INSERT INTO kb_product_work_member VALUES(81,71,55)");
        db.update("INSERT INTO kb_product_question VALUES(55,1,9,7,?,'group:1')", HASH);
        var work = impacts.read(9, WHOLE, "PRODUCT", 1, 10, WRITER, true).items().get(0);
        assertEquals("61", work.objectId());
        assertEquals("71", work.versionId());
        assertEquals("AFFECTED", work.status());
        assertTrue(impacts.read(9, WHOLE, "PRODUCT", 1, 10, WRITER, false).items().isEmpty());
        assertFalse(impacts.read(9, WHOLE, "PRODUCT", 1, 10, WRITER, false).hasMore());
    }

    private String paper() {
        var slots = new ArrayList<Object>();
        for (int i = 1; i <= 25; i++) {
            slots.add(JSONObject.of("seq", i, "slotId", "slot-" + i, "nodeId", "r",
                    "questionId", i > 23 ? "9" : Integer.toString(100 + i)));
        }
        return JSON.toJSONString(JSONObject.of("compositionId", "144", "structureVersion", 1,
                "schemaVersion", "kb-composition/v2", "type", "EXAM", "scoringMode", "NONE", "title", "合成",
                "nodes", List.of(JSONObject.of("level", "ROOT", "nodeId", "r", "title", "合成", "sortOrder", 1)),
                "slots", slots));
    }

    private static String field(DataInputStream input) throws Exception {
        int length = input.readInt();
        assertTrue(length > 0 && length <= 1024);
        byte[] bytes = input.readNBytes(length);
        try {
            assertEquals(length, bytes.length);
            return new String(bytes, StandardCharsets.UTF_8);
        } finally { Arrays.fill(bytes, (byte) 0); }
    }
}
