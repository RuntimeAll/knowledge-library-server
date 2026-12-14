package com.ruoyi.knowledge.review;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import com.alibaba.fastjson2.JSON;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.domain.KbOccurrence;
import com.ruoyi.knowledge.domain.KbSource;
import com.ruoyi.knowledge.mapper.KbOccurrenceMapper;
import com.ruoyi.knowledge.mapper.KbOutlineMapper;
import com.ruoyi.knowledge.mapper.KbOutlineNodeMapper;
import com.ruoyi.knowledge.mapper.KbQuestionMapper;
import com.ruoyi.knowledge.mapper.KbReviewMapper;
import com.ruoyi.knowledge.mapper.KbSourceMapper;
import com.ruoyi.knowledge.service.IKbCatalogService;
import com.ruoyi.knowledge.service.IKbSourceService;
import com.ruoyi.knowledge.service.impl.KbSourceServiceImpl;
import com.ruoyi.knowledge.service.impl.KnowledgeDictionary;
import com.ruoyi.knowledge.storage.IKbAssetService;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.aop.support.AopUtils;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.EnableAspectJAutoProxy;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.EncodedResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Runs against an empty, disposable MySQL 8.4 fixture on the dedicated loopback port. */
@EnabledIfEnvironmentVariable(named = "KB_OCCURRENCE_IMPACT_MYSQL", matches = "local-disposable")
class KbOccurrenceImpactMysqlTest {
    private static AnnotationConfigApplicationContext context;
    private static JdbcTemplate jdbc;
    private static KbReviewMapper reviews;
    private static IKbSourceService sources;
    private static KbOccurrenceMapper occurrences;

    @BeforeAll
    static void setup() throws Exception {
        var data = new DriverManagerDataSource(
                "jdbc:mysql://127.0.0.1:44613/occurrence_impact_fixture", "root", "");
        jdbc = new JdbcTemplate(data);
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE()", Integer.class));
        for (String script : List.of("ry_20260417.sql", "knowledge-assets.sql", "knowledge.sql", "knowledge-import-resume.sql",
                "knowledge-content-classification.sql", "knowledge-question-layout.sql", "knowledge-layout-experience.sql",
                "knowledge-kp-hierarchy.sql", "knowledge-textbook-dictionaries.sql", "knowledge-kp-textbook-bindings.sql",
                "knowledge-catalog.sql", "knowledge-prd108-v2-contracts.sql", "knowledge-question-v2-extensions-20261204.sql",
                "knowledge-personal-question-20261205.sql", "knowledge-outline-verification-20261130.sql",
                "knowledge-question-shared-content-20261213.sql")) {
            install(script, data);
        }

        var manager = new DataSourceTransactionManager(data);
        var sessionFactory = new SqlSessionFactoryBean();
        sessionFactory.setDataSource(data);
        sessionFactory.setMapperLocations(new ClassPathResource("mapper/knowledge/KbSourceMapper.xml"),
                new ClassPathResource("mapper/knowledge/KbQuestionMapper.xml"),
                new ClassPathResource("mapper/knowledge/KbReviewMapper.xml"),
                new ClassPathResource("mapper/knowledge/KbOccurrenceMapper.xml"));
        var session = new SqlSessionTemplate(sessionFactory.getObject());
        reviews = session.getMapper(KbReviewMapper.class);
        occurrences = session.getMapper(KbOccurrenceMapper.class);

        context = new AnnotationConfigApplicationContext();
        context.register(ProxyConfiguration.class);
        context.registerBean("transactionManager", PlatformTransactionManager.class, () -> manager);
        context.registerBean(KbReviewGate.class);
        context.registerBean(KbReviewService.class, () -> mock(KbReviewService.class));
        context.registerBean(KbReviewMapper.class, () -> reviews);
        context.registerBean(KbOutlineMapper.class, () -> mock(KbOutlineMapper.class));
        context.registerBean(KbOutlineNodeMapper.class, () -> mock(KbOutlineNodeMapper.class));
        context.registerBean(KbQualityWriteAspect.class);
        context.registerBean(KbSourceServiceImpl.class, () -> new KbSourceServiceImpl(
                session.getMapper(KbSourceMapper.class), occurrences, session.getMapper(KbQuestionMapper.class),
                mock(IKbAssetService.class), mock(KnowledgeDictionary.class), mock(IKbCatalogService.class)));
        context.registerBean(ImportWrite.class);
        context.refresh();
        sources = context.getBean(IKbSourceService.class);
        assertTrue(AopUtils.isAopProxy(sources));
    }

    @AfterAll
    static void close() {
        if (context != null) context.close();
    }

    @Test
    void addingAndEditingOneOccurrenceKeepsApprovedSameSourceSiblings() {
        seedSource(1784, "PARTIAL");
        seedSource(1785, "PARTIAL");
        for (long id : List.of(101L, 102L, 103L, 104L, 105L, 106L, 107L)) seedQuestion(id, "READY");
        seedQuestion(108, "DRAFT");
        derive(101, 102);
        derive(102, 103);
        derive(104, 105);
        seedOccurrence(40, 104, 1784, "1");
        seedOccurrence(41, 106, 1784, "2");
        seedOccurrence(42, 107, 1785, "1");
        var approved = List.of(101L, 102L, 103L, 104L, 105L, 106L, 107L);
        var sameSourceSurvivors = List.of(104L, 105L, 106L, 107L);
        var proof = approval(approved);
        assertEquals(approved, reviews.usableIds(approved, proof));

        context.getBean(ImportWrite.class).add(occurrence(108, 1784, "3"), false);
        assertQuestion(108, "DRAFT", 7);
        assertEquals(approved, reviews.usableIds(approved, proof));

        var rollbackRequest = occurrence(101, 1784, "4");
        assertThrows(IllegalStateException.class, () -> context.getBean(ImportWrite.class).add(rollbackRequest, true));
        assertNull(occurrences.selectById(rollbackRequest.getId()));
        assertEquals(approved, reviews.usableIds(approved, proof));

        var request = occurrence(101, 1784, "4");
        request.setId(40L);
        var created = sources.createOccurrence(request);
        assertNotEquals(40L, created.getId());
        assertEquals(101L, created.getQuestionId());
        assertEquals(104L, occurrences.selectById(40L).getQuestionId());
        for (long id : List.of(101L, 102L, 103L)) assertQuestion(id, "DRAFT", 8);
        assertEquals(sameSourceSurvivors, reviews.usableIds(approved, proof));
        assertEquals(0L, sources.get(1784L).getRowVersion());

        jdbc.update("UPDATE kb_question SET status='READY' WHERE id IN (101,102,103)");
        var freshProof = approval(approved);
        var reboundQuestion = occurrence(104, 1784, "4");
        reboundQuestion.setId(created.getId());
        reboundQuestion.setRowVersion(created.getRowVersion());
        assertEquals(400, assertThrows(ServiceException.class, () -> sources.updateOccurrence(reboundQuestion)).getCode());
        var reboundSource = occurrence(101, 1785, "4");
        reboundSource.setId(created.getId());
        reboundSource.setRowVersion(created.getRowVersion());
        assertEquals(400, assertThrows(ServiceException.class, () -> sources.updateOccurrence(reboundSource)).getCode());
        assertEquals(approved, reviews.usableIds(approved, freshProof));

        created.setPageFrom(2);
        var edited = sources.updateOccurrence(created);
        assertEquals(1L, edited.getRowVersion());
        for (long id : List.of(101L, 102L, 103L)) assertQuestion(id, "DRAFT", 9);
        assertEquals(sameSourceSurvivors, reviews.usableIds(approved, proof));

        assertEquals(409, assertThrows(ServiceException.class, () -> sources.deleteOccurrence(40L)).getCode());
        sources.deleteOccurrence(edited.getId());
        assertNull(occurrences.selectById(edited.getId()));
        assertEquals(sameSourceSurvivors, reviews.usableIds(approved, proof));
        assertEquals(409, assertThrows(ServiceException.class, () -> sources.delete(new Long[]{1784L})).getCode());

        var source = new KbSource();
        source.setId(1784L);
        source.setSourceKind("HANDOUT");
        source.setRowVersion(0L);
        source.setTitle("Updated source content");
        assertEquals(1L, sources.update(source).getRowVersion());
        for (long id : List.of(104L, 105L, 106L)) assertQuestion(id, "DRAFT", 8);
        assertQuestion(107, "READY", 7);
        assertEquals(List.of(107L), reviews.usableIds(approved, proof));
    }

    @Test
    void extractionProgressChangesOnlyOnTheFirstOccurrence() {
        seedSource(1786, "ORIGINAL_ONLY");
        seedSource(1787, "ORIGINAL_ONLY");
        seedQuestion(201, "DRAFT");
        seedQuestion(202, "READY");
        seedQuestion(203, "DRAFT");
        seedOccurrence(50, 202, 1787, "1");

        sources.createOccurrence(occurrence(201, 1786, "1"));
        var first = sources.get(1786L);
        assertEquals("PARTIAL", first.getExtractionStatus());
        assertEquals(1L, first.getRowVersion());

        var originalProof = approval(List.of(202L));
        assertEquals(List.of(202L), reviews.usableIds(List.of(202L), originalProof));
        sources.createOccurrence(occurrence(203, 1787, "2"));
        var legacy = sources.get(1787L);
        assertEquals("ORIGINAL_ONLY", legacy.getExtractionStatus());
        assertEquals(0L, legacy.getRowVersion());
        assertEquals(List.of(202L), reviews.usableIds(List.of(202L), originalProof));
    }

    private static String approval(List<Long> ids) {
        return JSON.toJSONString(ids.stream().map(id -> Map.of(
                "questionId", id, "rowVersion", reviews.questionVersion(id), "facts", reviews.facts(id))).toList());
    }

    private static void assertQuestion(long id, String status, long version) {
        assertEquals(status, jdbc.queryForObject("SELECT status FROM kb_question WHERE id=?", String.class, id));
        assertEquals(version, reviews.questionVersion(id));
    }

    private static void seedQuestion(long id, String status) {
        jdbc.update("""
                INSERT INTO kb_question(id,row_version,status,subject,title,stem_html,stem_hash)
                VALUES(?,7,?,'MATH','Fixture question','<p>Question</p>',REPEAT('a',64))
                """, id, status);
    }

    private static void seedSource(long id, String status) {
        jdbc.update("INSERT INTO kb_source(id,title,source_kind,extraction_status) VALUES(?,'Fixture source','HANDOUT',?)",
                id, status);
    }

    private static void seedOccurrence(long id, long question, long source, String number) {
        jdbc.update("""
                INSERT INTO kb_question_source(id,question_id,source_id,question_no,page_from,match_status)
                VALUES(?,?,?,?,1,'UNVERIFIED')
                """, id, question, source, number);
    }

    private static void derive(long parent, long child) {
        jdbc.update("""
                INSERT INTO kb_question_derivation(parent_question_id,child_question_id,is_primary,operation,change_note,preserved_note)
                VALUES(?,?,1,'CHANGE_VALUES','Updated values','Preserved method')
                """, parent, child);
    }

    private static KbOccurrence occurrence(long question, long source, String number) {
        var occurrence = new KbOccurrence();
        occurrence.setQuestionId(question);
        occurrence.setSourceId(source);
        occurrence.setQuestionNo(number);
        occurrence.setPageFrom(1);
        occurrence.setIntakeV2(true);
        return occurrence;
    }

    private static void install(String name, DriverManagerDataSource data) throws Exception {
        var sql = Files.readString(Path.of("..", "sql", name));
        if ("knowledge-prd108-v2-contracts.sql".equals(name)) {
            // knowledge.sql on this baseline already defines this column and check.
            sql = sql.replaceFirst("(?s)ALTER TABLE kb_question ADD COLUMN difficulty_coefficient[^;]+;", "")
                    .replaceFirst("(?s)ALTER TABLE kb_question ADD CONSTRAINT chk_question_difficulty_coefficient[^;]+;", "");
        }
        try (var connection = data.getConnection()) {
            ScriptUtils.executeSqlScript(connection,
                    new EncodedResource(new ByteArrayResource(sql.getBytes(StandardCharsets.UTF_8), name), StandardCharsets.UTF_8));
        }
    }

    @Configuration
    @EnableAspectJAutoProxy(proxyTargetClass = true)
    @EnableTransactionManagement(proxyTargetClass = true)
    static class ProxyConfiguration {}

    static class ImportWrite {
        private final IKbSourceService sources;

        ImportWrite(IKbSourceService sources) {
            this.sources = sources;
        }

        @KbQualityWrite
        @Transactional(propagation = Propagation.REQUIRES_NEW)
        public void add(KbOccurrence occurrence, boolean fail) {
            sources.createOccurrence(occurrence);
            if (fail) throw new IllegalStateException("Fixture rollback after creating the occurrence");
        }
    }
}
