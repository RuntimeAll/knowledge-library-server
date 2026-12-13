package com.ruoyi.knowledge.importing;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.github.pagehelper.Page;
import com.github.pagehelper.PageHelper;
import com.github.pagehelper.PageInterceptor;
import com.ruoyi.common.core.domain.model.LoginUser;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.domain.KbQuestion;
import com.ruoyi.knowledge.dto.KbQuestionQuery;
import com.ruoyi.knowledge.html.KbHtmlCodec;
import com.ruoyi.knowledge.importing.domain.KbImportBatch;
import com.ruoyi.knowledge.importing.mapper.KbImportMapper;
import com.ruoyi.knowledge.importing.mapper.QuestionSharedContentMapper;
import com.ruoyi.knowledge.importing.mapper.QuestionV2Mapper;
import com.ruoyi.knowledge.mapper.KbKpMapper;
import com.ruoyi.knowledge.mapper.KbOccurrenceMapper;
import com.ruoyi.knowledge.mapper.KbQuestionMapper;
import com.ruoyi.knowledge.review.KbReviewService;
import com.ruoyi.knowledge.service.IKbKpService;
import com.ruoyi.knowledge.service.IKbSourceService;
import com.ruoyi.knowledge.service.impl.KbQuestionServiceImpl;
import com.ruoyi.knowledge.service.impl.KnowledgeDictionary;
import com.ruoyi.knowledge.storage.IKbAssetService;
import com.ruoyi.knowledge.storage.domain.KbAsset;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.EncodedResource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.node.ObjectNode;

/** Uses an empty, dedicated schema on the local PRD-109-02 MySQL instance. */
@EnabledIfEnvironmentVariable(named = "KB_SHARED_TEST_JDBC_URL", matches = ".+")
class QuestionSharedContentMysqlTest {
    private static final String MIGRATION = "knowledge-question-shared-content-20261213.sql";
    private static final String ACTOR = "qcompat-fixture";
    private JdbcTemplate jdbc;
    private TransactionTemplate tx;
    private KbQuestionMapper questions;
    private QuestionSharedContentMapper content;
    private QuestionV2Writer writer;
    private KbQuestionServiceImpl service;
    private KbImportBatch batch;

    @Test
    void installsWithoutBackfillAndKeepsSameQuestionVersionsAcrossWritesAndQueries() throws Exception {
        installFixture();
        var before = jdbc.queryForList("SELECT id,row_version,status,stem_html,v2_record_json FROM kb_question ORDER BY id");
        var beforeLinks = jdbc.queryForList("SELECT * FROM kb_question_kp ORDER BY question_id,kp_id");
        script(MIGRATION);
        script(MIGRATION);
        assertEquals(before, jdbc.queryForList("SELECT id,row_version,status,stem_html,v2_record_json FROM kb_question ORDER BY id"));
        assertEquals(beforeLinks, jdbc.queryForList("SELECT * FROM kb_question_kp ORDER BY question_id,kp_id"));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM kb_question_content", Integer.class));
        prepareWriter();

        var original = json("""
            {"intent":"create","clientKey":"group-a","creationKind":"AUTHORED","authorshipNote":"课堂样本",
             "stem":"校园义卖","stemHtml":"<p>校园义卖</p>","answerHtml":"<p>解答参考<img src='answer-diagram'></p>",
             "metadata":{"subject":"MATH","questionType":"SOLVING","contentKind":"EXERCISE","unitKind":"GROUP",
               "kpIds":["11","12"],"primaryKpId":"11","contextType":"SCHOOL","difficultyLevel":3,
               "difficultySource":"AUTHOR_ESTIMATE","difficultyCoefficient":0.81234567890123456789,"goalTypes":["QUANTITY","数量关系"],
               "chapterRefs":[{"nodeId":"21","role":"PRIMARY"},{"nodeId":"22","role":"SECONDARY"}],
               "methods":[{"name":"方程","methodCode":"EQUATION","role":"MAIN"},
                          {"name":"算术","methodCode":"ARITHMETIC","role":"AUX"}]},
             "items":[{"key":"P1","questionType":"CHOICE","stem":"选出数量","stemHtml":"<p>选出数量</p>",
                       "options":[{"key":"A","text":"4"},{"key":"B","html":"<p>5</p>"}],"answerHtml":"<p>A</p>"},
                      {"key":"P2","questionType":"FILL","stem":"写出数量","stemHtml":"<p>写出数量</p>"}]}
            """);
        long id = write(0, original).getQuestionId();
        assertEquals(id, write(0, original).getQuestionId());
        assertEquals("REUSED", write(1, original).getStatus());

        KbQuestion created = service.get(id);
        created.includeReadRecord();
        var head = content.publicHead(id);
        assertEquals(head.revisionId(), created.getContentRevisionId());
        assertEquals(3, head.difficultyLevel());
        assertEquals("AUTHOR_ESTIMATE", head.difficultySource());
        assertEquals("SCHOOL", head.contextType());
        assertEquals(List.of("PRIMARY", "SECONDARY"), content.kps(head.id()).stream().map(QuestionSharedContentMapper.Kp::role).toList());
        assertEquals(List.of(11L, 12L), content.kps(head.id()).stream().map(QuestionSharedContentMapper.Kp::kpId).toList());
        assertEquals(List.of(new QuestionSharedContentMapper.Chapter(21, 0, "PRIMARY"),
                new QuestionSharedContentMapper.Chapter(22, 1, "SECONDARY")), content.chapters(head.id()));
        checkChapterProjection(created, List.of(new KbQuestion.ChapterName("21", "单价和总价"),
                new KbQuestion.ChapterName("22", "整数减法")));
        assertEquals(List.of("QUANTITY", "数量关系"), content.goals(head.id()).stream().map(QuestionSharedContentMapper.Goal::value).toList());
        assertEquals(List.of("P1", "P2"), content.parts(head.id()).stream().map(QuestionSharedContentMapper.Part::key).toList());
        assertEquals(List.of("P1", "P1"), content.options(head.id()).stream().map(QuestionSharedContentMapper.Option::part).toList());
        assertEquals(List.of(31L), content.assets(head.id()));
        assertEquals("EQUATION", created.getQuestionV2().getJSONObject("metadata").getJSONArray("methods").getJSONObject(0).getString("methodCode"));
        assertTrue(created.getAnswerHtml().contains("kb-asset:31"));
        assertEquals("校园义卖", created.getQuestionV2().getString("stem"));
        assertTrue(created.getStemHtml().contains("校园义卖"));
        var originalCoefficient = new BigDecimal("0.81234567890123456789");
        assertEquals(originalCoefficient, json(content.revision(head.id(), head.revisionId()))
                .path("metadata").path("difficultyCoefficient").decimalValue());
        assertEquals(originalCoefficient, created.getQuestionV2().getJSONObject("metadata").getBigDecimal("difficultyCoefficient"));

        var sibling = original.deepCopy().put("clientKey", "group-b");
        var siblingMetadata = (ObjectNode) sibling.path("metadata");
        ((ObjectNode) siblingMetadata.path("methods").get(0)).put("role", "AUX");
        ((ObjectNode) siblingMetadata.path("methods").get(1)).put("role", "MAIN");
        long otherId = write(2, sibling).getQuestionId();
        var search = query();
        assertEquals(List.of(id), pagedIds(search));
        search.setMethodRole("AUX");
        assertEquals(List.of(otherId), pagedIds(search));
        search.setOutlineNodeId(23L);
        assertTrue(pagedIds(search).isEmpty());

        var renamed = patch(id, created.getRowVersion(), """
            {"metadata":{"methods":[{"name":"算术","role":"MAIN"},{"name":"改名后方程","role":"AUX"}]}}
            """);
        assertEquals(409, assertThrows(ServiceException.class, () -> write(3, renamed)).getCode());
        var incomplete = patch(id, created.getRowVersion(), """
            {"metadata":{"difficultyLevel":4}}
            """);
        assertEquals(400, assertThrows(ServiceException.class, () -> write(3, incomplete)).getCode());
        var changed = patch(id, created.getRowVersion(), """
            {"clearFields":["answerHtml"],"metadata":{"methods":[{"name":"算术","role":"MAIN"},{"name":"方程","role":"AUX"}]}}
            """);
        write(3, changed);
        KbQuestion revised = service.get(id);
        assertEquals(created.getRowVersion() + 1, revised.getRowVersion());
        assertNotEquals(created.getContentRevisionId(), revised.getContentRevisionId());
        assertEquals(List.of("ARITHMETIC", "EQUATION"), content.methods(head.id()).stream().map(QuestionSharedContentMapper.Method::code).toList());
        assertEquals(List.of("MAIN", "AUX"), content.methods(head.id()).stream().map(QuestionSharedContentMapper.Method::role).toList());
        assertTrue(content.assets(head.id()).isEmpty());
        var retained = json(content.revision(head.id(), head.revisionId()));
        assertTrue(retained.path("answerHtml").asString().contains("kb-asset:31"));
        assertNull(content.revision(content.publicHead(otherId).id(), head.revisionId()));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM kb_question_content_revision_asset WHERE revision_id=? AND asset_id=31",
                Integer.class, head.revisionId()));
        assertEquals(409, assertThrows(ServiceException.class, () -> write(4, changed)).getCode());
        write(4, patch(id, revised.getRowVersion(), "{\"metadata\":{\"title\":\"只改标题\"}}"));
        assertEquals("EQUATION", content.methods(head.id()).get(1).code());
        write(5, patch(id, service.get(id).getRowVersion(), "{\"metadata\":{\"methods\":null}}"));
        assertTrue(content.methods(head.id()).isEmpty());
        assertEquals(2, content.parts(head.id()).size());

        failLateAndCheckRollback(original, id);
        var difficultyPatch = new KbQuestion();
        difficultyPatch.setId(id);
        difficultyPatch.setRowVersion(service.get(id).getRowVersion());
        difficultyPatch.setDifficultyCoefficient(new BigDecimal("0.71"));
        difficultyPatch.setUpdateBy(ACTOR);
        KbQuestion adjusted = tx.execute(status -> service.updateDifficultyMetadata(difficultyPatch, false));
        assertEquals(new BigDecimal("0.71"), json(content.revision(head.id(), adjusted.getContentRevisionId()))
                .path("metadata").path("difficultyCoefficient").decimalValue());
        assertEquals(3, adjusted.getDifficultyLevel());
        assertLegacyReads();
    }

    private void failLateAndCheckRollback(ObjectNode original, long id) {
        var before = service.get(id);
        jdbc.execute("""
                CREATE TRIGGER qcompat_force_revision_failure BEFORE INSERT ON kb_question_content_method
                FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'isolated rollback fixture'
                """);
        var invalid = original.deepCopy().put("clientKey", "rollback-fixture");
        assertThrows(DataAccessException.class, () -> write(6, invalid));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM kb_import_identity WHERE client_key='rollback-fixture'", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM kb_import_item WHERE batch_id=1 AND item_order=6", Integer.class));
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM kb_question_content", Integer.class));
        assertEquals(4, jdbc.queryForObject("SELECT COUNT(*) FROM kb_question", Integer.class));
        assertThrows(DataAccessException.class, () -> write(6, patch(id, before.getRowVersion(), """
                {"metadata":{"title":"事务失败的标题","methods":[{"name":"算术","role":"MAIN"}]}}
                """)));
        assertEquals(before.getTitle(), service.get(id).getTitle());
        assertEquals(before.getRowVersion(), service.get(id).getRowVersion());
        assertEquals(before.getContentRevisionId(), service.get(id).getContentRevisionId());
        jdbc.execute("DROP TRIGGER qcompat_force_revision_failure");
    }

    private void assertLegacyReads() {
        var legacy = service.get(902L);
        legacy.includeReadRecord();
        assertNull(legacy.getContentRevisionId());
        assertEquals("READY", legacy.getStatus());
        assertEquals(8L, legacy.getRowVersion());
        assertEquals(2, legacy.getQuestionV2().getJSONObject("metadata").getIntValue("difficultyLevel"));
        checkChapterProjection(legacy, List.of(new KbQuestion.ChapterName("21", "单价和总价")));
        var oldQuery = query();
        oldQuery.setDifficultyLevels(List.of(2));
        oldQuery.setMethodCode("LEGACY_METHOD");
        assertEquals(List.of(902L), pagedIds(oldQuery));
        assertEquals(8L, service.get(901L).getRowVersion());
        assertNull(service.get(901L).getV2RecordJson());
        assertEquals(409, assertThrows(ServiceException.class,
                () -> write(7, patch(901, 8, "{\"metadata\":{\"title\":\"历史题只读回退\"}}"))).getCode());
        assertNull(content.publicHead(902));
        assertNull(content.publicHead(901));
    }

    private void checkChapterProjection(KbQuestion question, List<KbQuestion.ChapterName> expected) {
        try {
            var login = new LoginUser(77L, null, null, Set.of("knowledge:question:query"));
            SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(login, null));
            service.includeChapterNames(question);
            assertTrue(question.getChapterNames().isEmpty());

            login = new LoginUser(77L, null, null, Set.of("knowledge:question:query", "knowledge:outline:query"));
            SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(login, null));
            service.includeChapterNames(question);
            assertEquals(expected, question.getChapterNames());
            assertTrue(questions.selectChapterNames(question.getId(), question.getRowVersion() + 1,
                    question.getContentRevisionId()).isEmpty());
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private List<Long> pagedIds(KbQuestionQuery query) {
        try {
            PageHelper.startPage(1, 10);
            var rows = questions.selectList(query);
            assertEquals(rows.size(), ((Page<?>) rows).getTotal());
            return rows.stream().map(KbQuestion::getId).toList();
        } finally {
            PageHelper.clearPage();
        }
    }

    private static KbQuestionQuery query() {
        var query = new KbQuestionQuery();
        query.setPurpose("MAINTENANCE");
        query.setKpId(11L);
        query.setExpand(false);
        query.setGrade("G7");
        query.setOutlineNodeId(21L);
        query.setDifficultyLevels(List.of(3));
        query.setMethodCode("EQUATION");
        query.setMethodRole("MAIN");
        return query;
    }

    private static ObjectNode patch(long id, long version, String data) {
        return json(data).put("intent", "update").put("clientKey", "update-" + version)
                .put("questionId", Long.toString(id)).put("rowVersion", Long.toString(version));
    }

    private com.ruoyi.knowledge.importing.domain.KbImportItem write(int order, ObjectNode record) {
        if (record.has("metadata") && "update".equals(record.path("intent").asString()))
            QuestionV2Extensions.validateCreateOnly(record.path("metadata"), record.path("clientKey").asString());
        return tx.execute(status -> writer.write(batch, order, record, json("{}"), Map.of("answer-diagram", 31L)));
    }

    private void installFixture() throws Exception {
        String url = System.getenv("KB_SHARED_TEST_JDBC_URL");
        assertTrue(url.matches("jdbc:mysql://127\\.0\\.0\\.1:(44131|4416[1-9])/qcompat_server_[a-z0-9_]+"));
        var data = new DriverManagerDataSource(url, "root", "");
        jdbc = new JdbcTemplate(data);
        tx = new TransactionTemplate(new DataSourceTransactionManager(data));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE()", Integer.class));
        for (String sql : List.of("ry_20260417.sql", "knowledge-assets.sql", "knowledge.sql", "knowledge-import-resume.sql",
                "knowledge-content-classification.sql", "knowledge-question-layout.sql", "knowledge-layout-experience.sql",
                "knowledge-textbook-dictionaries.sql", "knowledge-kp-textbook-bindings.sql", "knowledge-catalog.sql",
                "knowledge-prd108-v2-contracts.sql", "knowledge-question-v2-extensions-20261204.sql",
                "knowledge-personal-question-20261205.sql")) script(sql);
        jdbc.update("INSERT INTO kb_kp(id,name,subject) VALUES (11,'数量关系','MATH'),(12,'运算','MATH')");
        jdbc.update("INSERT INTO kb_outline(id,title,catalog_kind,subject,grade,status) VALUES"
                + "(20,'数学','TEXTBOOK','MATH','G7','CONFIRMED'),(24,'草稿目录','TEXTBOOK','MATH','G7','DRAFT')");
        jdbc.update("INSERT INTO kb_outline_node(id,outline_id,title) VALUES"
                + "(21,20,'单价和总价'),(22,20,'整数减法'),(23,24,'草稿章名')");
        jdbc.update("INSERT INTO kb_asset(asset_id,purpose,storage_provider,bucket_name,object_key,original_name,content_type,file_size,sha256,status)"
                + " VALUES(31,'QUESTION_IMAGE','LOCAL_FS','fixture','fixture.png','fixture.png','image/png',1,REPEAT('a',64),'READY')");
        jdbc.update("INSERT INTO kb_question(id,row_version,status,subject,title,stem_html,stem_hash) VALUES"
                + "(901,8,'READY','MATH','v1','<p>旧题</p>',REPEAT('b',64)),(902,8,'READY','MATH','v2','<p>旧题</p>',REPEAT('c',64))");
        jdbc.update("UPDATE kb_question SET v2_record_json=? WHERE id=902", """
                {"stem":"旧题","stemHtml":"<p>旧题</p>","metadata":{"kpIds":["11"],"difficultyLevel":2,
                 "difficultySource":"MANUAL","methods":[{"name":"旧解法","role":"MAIN","methodCode":"LEGACY_METHOD"}],
                 "chapterRefs":[{"nodeId":"21","role":"PRIMARY"},{"nodeId":"23","role":"SECONDARY"}]}}
                """);
        jdbc.update("INSERT INTO kb_question_kp(question_id,kp_id) VALUES(901,11),(902,11)");
        jdbc.update("INSERT INTO kb_import_batch(batch_id,idempotency_key,request_fingerprint,status,create_by,claim_token,lease_until)"
                + " VALUES(1,'fixture',REPEAT('a',64),'PROCESSING',?,'fixture-token',NOW()+INTERVAL 10 MINUTE)", ACTOR);
    }

    private void script(String name) throws Exception {
        String sql = Files.readString(Path.of("..", "sql", name));
        if (name.equals("knowledge-prd108-v2-contracts.sql")) {
            // The current baseline already creates these two schema objects.
            sql = sql.replaceFirst("(?s)ALTER TABLE kb_question ADD COLUMN difficulty_coefficient[^;]+;", "")
                    .replaceFirst("(?s)ALTER TABLE kb_question ADD CONSTRAINT chk_question_difficulty_coefficient[^;]+;", "");
        }
        try (var connection = jdbc.getDataSource().getConnection()) {
            ScriptUtils.executeSqlScript(connection,
                    new EncodedResource(new ByteArrayResource(sql.getBytes(StandardCharsets.UTF_8), name), StandardCharsets.UTF_8));
        }
    }

    private void prepareWriter() throws Exception {
        var factory = new SqlSessionFactoryBean();
        factory.setDataSource(jdbc.getDataSource());
        factory.setMapperLocations(new ClassPathResource("mapper/knowledge/KbQuestionMapper.xml"),
                new ClassPathResource("mapper/knowledge/KbKpMapper.xml"),
                new ClassPathResource("mapper/knowledge/KbReviewMapper.xml"),
                new ClassPathResource("mapper/knowledge/KbImportMapper.xml"));
        var interceptor = new PageInterceptor();
        var props = new Properties();
        props.setProperty("helperDialect", "mysql");
        interceptor.setProperties(props);
        factory.setPlugins(interceptor);
        var sessions = factory.getObject();
        sessions.getConfiguration().addMapper(QuestionV2Mapper.class);
        sessions.getConfiguration().addMapper(QuestionSharedContentMapper.class);
        var session = new SqlSessionTemplate(sessions);
        questions = session.getMapper(KbQuestionMapper.class);
        content = session.getMapper(QuestionSharedContentMapper.class);
        var shared = new QuestionSharedContentService(content);
        var assets = mock(IKbAssetService.class);
        var diagram = new KbAsset();
        diagram.setAssetId(31L);
        diagram.setPurpose("QUESTION_IMAGE");
        diagram.setContentType("image/png");
        diagram.setSha256("a".repeat(64));
        when(assets.requireReady(31L)).thenReturn(diagram);
        service = new KbQuestionServiceImpl(questions, session.getMapper(KbKpMapper.class), mock(IKbKpService.class),
                assets, mock(KbOccurrenceMapper.class), mock(KnowledgeDictionary.class), mock(KbReviewService.class), shared);
        writer = new QuestionV2Writer(session.getMapper(KbImportMapper.class), session.getMapper(QuestionV2Mapper.class),
                service, mock(IKbSourceService.class), assets, new KbHtmlCodec(), shared);
        batch = new KbImportBatch();
        batch.setBatchId(1L);
        batch.setClaimToken("fixture-token");
        batch.setCreateBy(ACTOR);
    }

    private static ObjectNode json(String value) {
        return (ObjectNode) QuestionV2Validator.JSON.readTree(value);
    }
}
