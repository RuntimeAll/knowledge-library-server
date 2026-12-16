package com.ruoyi.knowledge.layout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ruoyi.knowledge.mapper.KbLayoutMapper;
import java.util.List;
import java.util.stream.Stream;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** Exercises the real dynamic mapper with the same query bean used by the controller. */
class KbExperienceMapperTest {
    private static final String NAMESPACE = "com.ruoyi.knowledge.mapper.KbLayoutMapper.";

    static Stream<Arguments> experienceQueries() {
        return Stream.of(
                Arguments.of(null, null, null, "SELECT * FROM kb_experience WHERE status <> 'ARCHIVED' ORDER BY id DESC", List.of()),
                Arguments.of("简便", null, null,
                        "SELECT * FROM kb_experience WHERE name LIKE CONCAT('%',?,'%') AND status <> 'ARCHIVED' ORDER BY id DESC",
                        List.of("name")),
                Arguments.of(null, "ACTIVE", null,
                        "SELECT * FROM kb_experience WHERE status=? ORDER BY id DESC", List.of("status")),
                Arguments.of(null, "ARCHIVED", null,
                        "SELECT * FROM kb_experience WHERE status=? ORDER BY id DESC", List.of("status")),
                Arguments.of(null, null, "LAYOUT", "SELECT * FROM kb_experience WHERE status <> 'ARCHIVED' ORDER BY id DESC", List.of()),
                Arguments.of("简便", "ACTIVE", "LAYOUT",
                        "SELECT * FROM kb_experience WHERE name LIKE CONCAT('%',?,'%') AND status=? ORDER BY id DESC",
                        List.of("name", "status")),
                Arguments.of("", "", "", "SELECT * FROM kb_experience WHERE status <> 'ARCHIVED' ORDER BY id DESC", List.of()));
    }

    @ParameterizedTest
    @MethodSource("experienceQueries")
    void experienceListUsesOnlySupportedQueryProperties(
            String name, String status, String type, String expectedSql, List<String> parameters) throws Exception {
        var configuration = configuration(null);
        var bound = configuration.getMappedStatement(NAMESPACE + "experiences")
                .getBoundSql(query(name, status, type));
        assertEquals(expectedSql, bound.getSql().replaceAll("\\s+", " ").trim());
        assertEquals(parameters, bound.getParameterMappings().stream().map(mapping -> mapping.getProperty()).toList());
    }

    @Test
    void renderJobListRetainsItsOwnIdempotencyFilter() throws Exception {
        var configuration = configuration(null);
        var query = new KbRenderJob();
        query.setActorUserId(42L);
        query.setStatus("SUCCEEDED");
        query.setIdempotencyKey("kbm021-render-key");
        var bound = configuration.getMappedStatement(NAMESPACE + "jobs").getBoundSql(query);
        assertTrue(bound.getSql().contains("idempotency_key=?"));
        assertEquals(List.of("actorUserId", "status", "idempotencyKey"),
                bound.getParameterMappings().stream().map(mapping -> mapping.getProperty()).toList());
    }

    @Test
    void renderJobVersionFilterCombinesWithExistingScopeAndStatus() throws Exception {
        var query = new KbRenderJob();
        query.setTemplateVersionId(300L);
        query.setExperienceId(12L);
        query.setActorUserId(42L);
        query.setStatus("SUCCEEDED");
        var mapped = configuration(null).getMappedStatement(NAMESPACE + "jobs");
        var exact = mapped.getBoundSql(query);
        assertTrue(exact.getSql().contains("template_version_id=?"));
        assertTrue(exact.getSql().contains("actor_user_id=?"));
        assertTrue(exact.getSql().contains("JOIN kb_experience_version v ON v.id=j.template_version_id"));
        assertTrue(exact.getSql().contains("v.experience_id=?"));
        assertEquals(List.of("actorUserId", "templateVersionId", "experienceId", "status"),
                exact.getParameterMappings().stream().map(mapping -> mapping.getProperty()).toList());
        query.setTemplateVersionId(null);
        assertFalse(mapped.getBoundSql(query).getSql().contains("template_version_id=?"));
        query.setExperienceId(null);
        assertFalse(mapped.getBoundSql(query).getSql().contains("JOIN kb_experience_version"));
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "KB_EXPERIENCE_TEST_JDBC_URL", matches = ".+")
    void experienceFiltersExecuteAgainstIsolatedMysqlTemporaryFixture() throws Exception {
        String url = System.getenv("KB_EXPERIENCE_TEST_JDBC_URL");
        assertTrue(url.matches("jdbc:mysql://127\\.0\\.0\\.1:13308/kbm021_experience_test_20261108(?:\\?.*)?"),
                "Only the dedicated local fixture schema is permitted; never the cloud database");
        var data = new DriverManagerDataSource(url, "root", "");
        var environment = new Environment("experience-query-test", new JdbcTransactionFactory(), data);
        var factory = new SqlSessionFactoryBuilder().build(configuration(environment));
        try (var session = factory.openSession()) {
            try (var statement = session.getConnection().createStatement()) {
                statement.execute("CREATE TEMPORARY TABLE kb_experience (id BIGINT PRIMARY KEY, "
                        + "code VARCHAR(64), name VARCHAR(200), experience_type VARCHAR(32), status VARCHAR(20))");
                statement.executeUpdate("INSERT INTO kb_experience VALUES "
                        + "(1,'fixture-1','简便运算 A','LAYOUT','ACTIVE'),"
                        + "(2,'fixture-2','简便运算 B','LAYOUT','DISABLED'),"
                        + "(3,'fixture-3','知识清单','LAYOUT','ACTIVE'),"
                        + "(4,'fixture-4','简便运算 C','LAYOUT','ARCHIVED')");
            }
            var mapper = session.getMapper(KbLayoutMapper.class);
            assertEquals(List.of(3L, 2L, 1L), ids(mapper.experiences(query(null, null, null))));
            assertEquals(List.of(2L, 1L), ids(mapper.experiences(query("简便", null, null))));
            assertEquals(List.of(3L, 1L), ids(mapper.experiences(query(null, "ACTIVE", null))));
            assertEquals(List.of(3L, 2L, 1L), ids(mapper.experiences(query(null, null, "LAYOUT"))));
            assertEquals(List.of(1L), ids(mapper.experiences(query("简便", "ACTIVE", "LAYOUT"))));
            assertEquals(List.of(4L), ids(mapper.experiences(query("简便", "ARCHIVED", null))));
            assertEquals("ARCHIVED", mapper.experience(4L).getStatus());
            assertEquals(List.of(), ids(mapper.experiences(query("不存在", "ACTIVE", null))));
            session.rollback();
        }
    }

    private static Configuration configuration(Environment environment) throws Exception {
        var configuration = environment == null ? new Configuration() : new Configuration(environment);
        String resource = "mapper/knowledge/KbLayoutMapper.xml";
        try (var input = KbExperienceMapperTest.class.getClassLoader().getResourceAsStream(resource)) {
            assertNotNull(input);
            new XMLMapperBuilder(input, configuration, resource, configuration.getSqlFragments()).parse();
        }
        return configuration;
    }

    private static KbExperience query(String name, String status, String type) {
        var query = new KbExperience();
        query.setName(name);
        query.setStatus(status);
        query.setExperienceType(type);
        return query;
    }

    private static List<Long> ids(List<KbExperience> experiences) {
        return experiences.stream().map(KbExperience::getId).toList();
    }
}
