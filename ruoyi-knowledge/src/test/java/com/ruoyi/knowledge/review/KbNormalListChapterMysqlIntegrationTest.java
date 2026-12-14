package com.ruoyi.knowledge.review;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.springframework.test.util.ReflectionTestUtils.invokeMethod;
import static org.springframework.test.util.ReflectionTestUtils.setField;

import com.github.pagehelper.Page;
import com.github.pagehelper.PageHelper;
import com.github.pagehelper.PageInterceptor;
import com.ruoyi.knowledge.domain.KbQuestion;
import com.ruoyi.knowledge.dto.KbQuestionQuery;
import com.ruoyi.knowledge.html.KbHtmlCodec;
import com.ruoyi.knowledge.importing.KbRecordHtmlConverter;
import com.ruoyi.knowledge.mapper.KbQuestionMapper;
import com.ruoyi.knowledge.mapper.KbReviewMapper;
import com.ruoyi.knowledge.service.IKbQuestionService;
import com.ruoyi.knowledge.service.impl.KnowledgeDictionary;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** Exercises the real count/page SQL on the task's isolated MySQL port. */
@EnabledIfEnvironmentVariable(named = "KB_NORMAL_LIST_TEST_JDBC_URL", matches = ".+")
class KbNormalListChapterMysqlIntegrationTest {
    @TempDir Path directory;
    private final KbReviewMysqlIntegrationTest fixture = new KbReviewMysqlIntegrationTest();

    @BeforeEach
    void setUp() throws Exception {
        String url = System.getenv("KB_NORMAL_LIST_TEST_JDBC_URL");
        assertEquals("jdbc:mysql://127.0.0.1:44610/prd010_review_test", url);
        fixture.source = new DriverManagerDataSource(url, "root", "");
        fixture.jdbc = new JdbcTemplate(fixture.source);
        invokeMethod(fixture, "createFixture");
        fixture.jdbc.execute("CREATE TABLE IF NOT EXISTS kb_question_content_revision (id BIGINT PRIMARY KEY, content_id BIGINT)");
        fixture.jdbc.execute("CREATE TABLE IF NOT EXISTS kb_question_content_kp (content_id BIGINT, kp_id BIGINT, role VARCHAR(16))");
        if (fixture.jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.columns"
                + " WHERE table_schema=DATABASE() AND table_name='kb_question' AND column_name='v2_record_json'", Integer.class) == 0) {
            fixture.jdbc.execute("ALTER TABLE kb_question ADD COLUMN v2_record_json JSON,"
                    + " ADD FULLTEXT INDEX ft_finder_fixture (stem_text)");
        }
        fixture.observed = new KbReviewMysqlIntegrationTest.ObservedDataSource(fixture.source);
        fixture.manager = new DataSourceTransactionManager(fixture.observed);
        var factory = new SqlSessionFactoryBean();
        factory.setDataSource(fixture.observed);
        factory.setMapperLocations(new ClassPathResource("mapper/knowledge/KbQuestionMapper.xml"),
                new ClassPathResource("mapper/knowledge/KbReviewMapper.xml"),
                new ClassPathResource("mapper/knowledge/KbOccurrenceMapper.xml"));
        var paging = new PageInterceptor();
        var properties = new Properties();
        properties.setProperty("helperDialect", "mysql");
        paging.setProperties(properties);
        factory.setPlugins(paging);
        fixture.session = new SqlSessionTemplate(factory.getObject());
        fixture.questions = fixture.session.getMapper(KbQuestionMapper.class);
        fixture.mapper = fixture.session.getMapper(KbReviewMapper.class);
        fixture.ledger = new KbReviewLedger(directory.toString());
        fixture.gate = new KbReviewGate();
        fixture.proofs = new KbReviewProofs(fixture.ledger, fixture.gate, fixture.mapper, fixture.questions,
                mock(KbCandidateProxy.class), new KbRecordHtmlConverter(), new KbHtmlCodec());
        fixture.service = new KbReviewService(fixture.ledger, fixture.gate, fixture.questions, fixture.mapper,
                mock(KnowledgeDictionary.class), fixture.proofs, fixture.manager, true);
        invokeMethod(KbReviewMysqlIntegrationTest.class, "login");
    }

    @AfterEach
    void close() throws Exception {
        fixture.close();
    }

    @Test
    void chapterGateFiltersBothCountsAndPagesAcrossNormalListPaths() {
        long first = approved();
        long second = approved();
        long outdated = approved();
        var capturedFacts = fixture.mapper.facts(outdated);
        fixture.jdbc.update("UPDATE kb_outline SET review_stamp=JSON_ARRAY(row_version,status,subject,catalog_kind),"
                + " status='DRAFT' WHERE id=?", outdated);
        assertEquals(capturedFacts, fixture.mapper.facts(outdated), "the original approval facts are still visible");
        assertChapter(outdated, false);

        long imported = imported();
        assertChapter(imported, true);
        long incomplete = imported();
        fixture.jdbc.update("INSERT INTO kb_question_kp VALUES (?,?)", incomplete, first);
        fixture.jdbc.update("DELETE FROM kb_outline_node_kp WHERE node_id=? AND kp_id=?", incomplete, incomplete);
        assertChapter(incomplete, false);
        long noPoints = imported();
        fixture.jdbc.update("DELETE FROM kb_question_kp WHERE question_id=?", noPoints);
        assertChapter(noPoints, false);

        try (AnnotationConfigApplicationContext context = invokeMethod(fixture, "context")) {
            var service = context.getBean(IKbQuestionService.class);
            var query = new KbQuestionQuery();
            query.setPurpose("NORMAL");
            query.setIds(List.of(first, second, outdated, imported, incomplete, noPoints));
            assertPages(service, query, List.of(second, first), 5);

            query.setQuery("chapterkilometer");
            query.setMatchMode("FULLTEXT");
            assertPages(service, query, List.of(second, first), 5);

            setField(fixture.service, "misiaiPublicationEnabled", true);
            query.setQuery(null);
            query.setMatchMode(null);
            assertPages(service, query, List.of(imported, second, first), 6);

            query.setIds(List.of(outdated, incomplete, noPoints));
            var none = page(service, query, 1, 10);
            assertEquals(0, none.getTotal());
            assertTrue(none.isEmpty());
            assertEquals(1, fixture.observed.sql.size(), "empty normal result performs only COUNT");

            query.setPurpose("MAINTENANCE");
            var diagnostic = page(service, query, 1, 10);
            assertEquals(3, diagnostic.getTotal());
            assertEquals(List.of(noPoints, incomplete, outdated), ids(diagnostic));
        }
    }

    private void assertPages(IKbQuestionService service, KbQuestionQuery query, List<Long> expected, int queryCount) {
        for (int size : List.of(1, 10)) {
            var first = page(service, query, 1, size);
            assertEquals(expected.size(), first.getTotal());
            assertEquals(expected.subList(0, Math.min(size, expected.size())), ids(first));
            assertEquals(queryCount, fixture.observed.sql.size());
        }
        var next = page(service, query, 2, 1);
        assertEquals(expected.size(), next.getTotal());
        assertEquals(expected.subList(1, 2), ids(next));
        var pastEnd = page(service, query, expected.size() + 1, 1);
        assertEquals(expected.size(), pastEnd.getTotal());
        assertTrue(pastEnd.isEmpty());
    }

    private Page<KbQuestion> page(IKbQuestionService service, KbQuestionQuery query, int number, int size) {
        fixture.observed.sql.clear();
        PageHelper.startPage(number, size).setReasonable(false);
        return (Page<KbQuestion>) service.list(query);
    }

    private static List<Long> ids(Page<KbQuestion> page) {
        return page.stream().map(KbQuestion::getId).toList();
    }

    private void assertChapter(long id, boolean expected) {
        var readiness = fixture.service.readiness(id);
        assertEquals("1", readiness.rowVersion());
        assertEquals("READY", readiness.status());
        assertEquals(expected, readiness.checks().stream().filter(check -> "CHAPTER".equals(check.code()))
                .findFirst().orElseThrow().passed());
    }

    private long seed() {
        Long id = invokeMethod(fixture, "seed");
        fixture.jdbc.update("UPDATE kb_question SET stem_text='chapterkilometer' WHERE id=?", id);
        return id;
    }

    private long approved() {
        long id = seed();
        ReviewModels.Command command = invokeMethod(fixture, "command", id, "chapter-list-" + id, 0L);
        fixture.service.act(id, "APPROVE", command);
        assertTrue(fixture.service.readiness(id).eligible());
        return id;
    }

    private long imported() {
        long id = seed();
        fixture.jdbc.update("UPDATE kb_question SET status='READY',row_version=1 WHERE id=?", id);
        fixture.jdbc.update("INSERT INTO kb_import_identity VALUES (?,?,?,?)",
                "misiai-published-v1:" + id + ":1", "__misiai_publication_20261125__", id, "a".repeat(64));
        return id;
    }
}
