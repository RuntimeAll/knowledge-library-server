package com.ruoyi.knowledge.layout;

import com.ruoyi.knowledge.mapper.KbExperienceProductBindingMapper;
import com.ruoyi.knowledge.mapper.KbProductMapper;
import static com.ruoyi.knowledge.layout.KbExperienceDeletionCheck.Type.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="KB_TEMPLATE_BIND_TEST_JDBC", matches=".+")
class KbExperienceProductBindingMysqlTest {
    @Test
    void mapperJoinsThreeLineagesAndPersistsOverridesPagedWithoutDoubleCounting() throws Exception {
        String url = System.getenv("KB_TEMPLATE_BIND_TEST_JDBC");
        assertTrue(url.matches("jdbc:mysql://127\\.0\\.0\\.1:23378/kb_binding_mtest(?:\\?.*)?"),
                "Use the empty local template-binding integration database");
        var ds = new SingleConnectionDataSource(url, System.getenv("KB_TEMPLATE_BIND_TEST_USER"),
                System.getenv("KB_TEMPLATE_BIND_TEST_PASSWORD"), true);
        try {
            JdbcTemplate jdbc = new JdbcTemplate(ds);
            assertEquals(0, jdbc.queryForObject(
                    "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE()", Integer.class));
            try {
                fixture(jdbc);
                var session = session(ds);
                var mapper = session.getMapper(KbExperienceProductBindingMapper.class);
                var products = session.getMapper(KbProductMapper.class);
                assertEquals(5, mapper.count(1L, null, ""));
                assertEquals(List.of("105", "104"), mapper.list(1L, null, "", null, 0, 2)
                        .stream().map(KbExperienceProductBindingService.Row::productId).toList());
                assertEquals(List.of("103", "102"), mapper.list(1L, null, "", null, 2, 2)
                        .stream().map(KbExperienceProductBindingService.Row::productId).toList());
                var renderedAndArchived = mapper.list(1L, 11L, "", 101L, 0, 1).get(0);
                assertEquals("ARCHIVE,RENDER", renderedAndArchived.source());
                assertEquals("STUDENT", renderedAndArchived.audienceRole());
                assertTrue(renderedAndArchived.publishedInSale());
                assertEquals("ON_SALE", renderedAndArchived.publicationStatus());
                assertEquals(1, mapper.count(1L, 12L, "104"));
                assertEquals(1, mapper.count(1L, null, "原卷"));
                assertEquals(0, mapper.count(2L, null, ""));
                assertEquals(List.of(
                        new KbExperienceDeletionCheck.Row(ARCHIVE_PRODUCT, "11", "101", 2L),
                        new KbExperienceDeletionCheck.Row(ARCHIVE_PRODUCT, "11", "103", 2L),
                        new KbExperienceDeletionCheck.Row(CLIENT_SUBMISSION, "11", "1001", 2L),
                        new KbExperienceDeletionCheck.Row(CLIENT_SUBMISSION, "12", "1002", 2L),
                        new KbExperienceDeletionCheck.Row(RENDER_JOB, "11", "10", 1L)),
                        mapper.deleteBlockers(1L));

                assertEquals(1, mapper.insert(1L, 101L, null, "EXCLUDED", "test"));
                assertEquals(4, mapper.count(1L, null, ""));
                assertEquals("EXCLUDED", mapper.manual(1L,101L).state());
                assertEquals(2, mapper.deleteBlockers(1L).stream().filter(r -> r.type() == ARCHIVE_PRODUCT).count());
                assertEquals(0, mapper.update(1L,101L,12L,"BOUND","test",0L));
                assertEquals(1, mapper.update(1L,101L,12L,"BOUND","test",1L));
                assertEquals(0, mapper.count(1L, 11L, "101"));
                assertEquals(1, mapper.count(1L, 12L, "101"));
                var manual = mapper.list(1L, null, "", 101L, 0, 1).get(0);
                assertEquals("12", manual.templateVersionId());
                assertEquals("MANUAL", manual.source());
                assertEquals(2L, manual.rowVersion());
                assertEquals(1, mapper.boundVersion(12L));
                assertTrue(mapper.deleteBlockers(1L).contains(new KbExperienceDeletionCheck.Row(MANUAL_BINDING, "12", "101", 1L)));

                assertEquals(1, mapper.insert(2L, 106L, null, "BOUND", "test"));
                assertNull(mapper.list(2L, null, "", 106L, 0, 1).get(0).templateVersionId());
                assertEquals(0, mapper.count(2L, 21L, ""));
                assertEquals(1, mapper.insert(2L, 101L, 21L, "BOUND", "test"));
                assertEquals(2, products.excludeTemplateBindings(101L, "retiring-actor"));
                assertEquals(0, products.excludeTemplateBindings(101L, "retiring-actor"));
                assertEquals(new KbExperienceProductBindingService.Manual("EXCLUDED", 3L, null),
                        mapper.manual(1L, 101L));
                assertEquals(new KbExperienceProductBindingService.Manual("EXCLUDED", 2L, null),
                        mapper.manual(2L, 101L));
                assertEquals(2, mapper.deleteBlockers(1L).stream().filter(r -> r.type() == ARCHIVE_PRODUCT).count());
                assertEquals(1, mapper.update(2L,106L,null,"EXCLUDED","test",1L));
                assertTrue(mapper.deleteBlockers(2L).isEmpty());
                assertEquals(2, mapper.deleteExclusions(2L));
                assertNull(mapper.manual(2L,106L));
            } finally {
                jdbc.execute("""
                        DROP TABLE IF EXISTS kb_experience_product_binding,kb_client_result_file,
                         kb_client_result_set,kb_client_submission,kb_product_work_member,kb_product_work_version,
                         kb_render_job,kb_publication_product,kb_publication,kb_product_profile,kb_product,
                         kb_experience_version,kb_experience
                        """);
            }
        } finally {
            ds.destroy();
        }
    }

    private static SqlSessionTemplate session(SingleConnectionDataSource ds) throws Exception {
        var factory = new SqlSessionFactoryBean();
        factory.setDataSource(ds);
        factory.setMapperLocations(new ClassPathResource("mapper/knowledge/KbExperienceProductBindingMapper.xml"),
                new ClassPathResource("mapper/knowledge/KbProductMapper.xml"));
        return new SqlSessionTemplate(factory.getObject());
    }

    private static void fixture(JdbcTemplate jdbc) throws Exception {
        var tables = List.of(
                "CREATE TABLE kb_experience (id BIGINT PRIMARY KEY)",
                "CREATE TABLE kb_experience_version (id BIGINT PRIMARY KEY,experience_id BIGINT,version_no INT,definition_hash CHAR(64))",
                "CREATE TABLE kb_product (id BIGINT PRIMARY KEY,title VARCHAR(100),asset_id BIGINT,root_product_id BIGINT,"
                        + "version_no INT,render_job_id BIGINT,snapshot_json JSON)",
                "CREATE TABLE kb_product_profile (product_id BIGINT PRIMARY KEY,audience_role VARCHAR(24),catalog_status VARCHAR(24) DEFAULT 'DRAFT')",
                "CREATE TABLE kb_publication (id BIGINT PRIMARY KEY,status VARCHAR(20),last_sale_operation_id BIGINT,"
                        + "legacy_sale_status VARCHAR(20))",
                "CREATE TABLE kb_publication_product (product_id BIGINT,publication_id BIGINT)",
                "CREATE TABLE kb_render_job (id BIGINT PRIMARY KEY,template_version_id BIGINT)",
                "CREATE TABLE kb_client_submission (id BIGINT PRIMARY KEY,layout_version_id BIGINT,config_json JSON)",
                "CREATE TABLE kb_client_result_set (id BIGINT PRIMARY KEY,submission_id BIGINT,product_version_id BIGINT,product_work_id BIGINT)",
                "CREATE TABLE kb_client_result_file (result_set_id BIGINT,product_id BIGINT)",
                "CREATE TABLE kb_product_work_version (id BIGINT PRIMARY KEY,work_id BIGINT)",
                "CREATE TABLE kb_product_work_member (version_id BIGINT,product_id BIGINT)"
        );
        for (String sql : tables) jdbc.execute(sql);
        jdbc.execute(Files.readString(Path.of("../sql/knowledge-experience-product-binding-20261216.sql")));
        jdbc.update("INSERT INTO kb_experience VALUES (1),(2)");
        jdbc.update("INSERT INTO kb_experience_version VALUES (11,1,1,REPEAT('a',64)),(12,1,2,REPEAT('b',64)),(21,2,1,REPEAT('c',64))");
        jdbc.update("INSERT INTO kb_render_job VALUES (10,11)");
        jdbc.update("""
                INSERT INTO kb_product VALUES
                 (101,'原卷',201,101,1,10,
                  JSON_OBJECT('v2Archive',JSON_OBJECT('templateRef',JSON_OBJECT(
                   'templateId','1','versionNo',1,'definitionHash',REPEAT('a',64))))),
                 (102,'教师用卷',202,102,1,NULL,NULL),
                 (103,'已归档校本材料',203,103,1,NULL,
                  JSON_OBJECT('v2Archive',JSON_OBJECT('templateRef',JSON_OBJECT(
                   'templateId','1','templateVersionId','11','versionNo',1,'definitionHash',REPEAT('a',64))))),
                 (104,'客户端主件',204,104,1,NULL,NULL),(105,'客户端答案',205,105,1,NULL,NULL),
                 (106,'独立作品',206,106,1,NULL,NULL)
                """);
        jdbc.update("INSERT INTO kb_product_profile(product_id,audience_role) VALUES (101,'STUDENT'),(102,'INLINE_ANSWER')");
        jdbc.update("INSERT INTO kb_publication VALUES(17,'ON_SALE',19,NULL)");
        jdbc.update("INSERT INTO kb_publication_product VALUES(101,17)");
        jdbc.update("""
                INSERT INTO kb_client_submission VALUES (1001,11,JSON_OBJECT()),
                 (1002,NULL,JSON_OBJECT('materialTemplateRef',JSON_OBJECT('versionId','12'),
                    'materialTemplateSnapshot',JSON_OBJECT('experienceId','1')))
                """);
        jdbc.update("INSERT INTO kb_client_result_set VALUES(1501,1001,NULL,NULL),(1502,1002,900,908)");
        jdbc.update("INSERT INTO kb_client_result_file VALUES (1501,102),(1502,104)");
        jdbc.update("INSERT INTO kb_product_work_version VALUES (900,908)");
        jdbc.update("INSERT INTO kb_product_work_member VALUES (900,104),(900,105)");
    }
}
