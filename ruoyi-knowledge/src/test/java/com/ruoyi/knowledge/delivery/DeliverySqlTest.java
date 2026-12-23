package com.ruoyi.knowledge.delivery;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.mapper.KbAgentSubmissionMapper;
import com.ruoyi.knowledge.mapper.KbProductMapper;
import java.io.DataInputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import static com.ruoyi.knowledge.delivery.DeliveryFixture.request;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Opt-in only. No write before checking the instance and all session-local shadow tables. */
@EnabledIfSystemProperty(named = "kb.delivery.fixture", matches = "isolated-no230")
class DeliverySqlTest {
    private static final String URL = "jdbc:mysql://127.0.0.1:23308/kb_development"
            + "?autoReconnect=false&allowMultiQueries=false&connectTimeout=3000&socketTimeout=10000";
    private JdbcTemplate db;

    @Test
    void sameKeyTwoHistoriesAndOldBindingsOnTemporaryTables() throws Exception {
        var input = new DataInputStream(System.in);
        assertEquals(230_023_308, input.readInt());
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
            var factory = new SqlSessionFactoryBean();
            factory.setDataSource(ds);
            factory.setMapperLocations(new ClassPathResource("mapper/knowledge/KbAgentSubmissionMapper.xml"),
                    new ClassPathResource("mapper/knowledge/KbProductMapper.xml"));
            var session = new SqlSessionTemplate(factory.getObject());
            var files = session.getMapper(KbProductMapper.class);
            var keys = session.getMapper(KbAgentSubmissionMapper.class);
            var bindings = new DeliveryBindings(db);
            var fixture = new DeliveryFixture(files, keys, bindings);
            var tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
            tx.executeWithoutResult(status -> {
                status.setRollbackOnly();
                verifyBindings(bindings);
                exercise(fixture, keys);
                assertEquals(4, count("kb_product"));
                assertEquals(4, count("kb_agent_submission"));
                assertEquals(0, count("kb_product_question"));
            });
            assertEquals(0, count("kb_product"));
            assertEquals(0, count("kb_agent_submission"));
            assertEquals(0, count("kb_product_question"));
            assertEquals(0, count("kb_experience_product_binding"));
        }
    }

    private void exercise(DeliveryFixture fixture, KbAgentSubmissionMapper keys) {
        for (String side : List.of("SHOW", "HIDE")) {
            long asset = "SHOW".equals(side) ? 1000L : 2000L;
            var old = fixture.submit.saveProduct(request(side, asset, null), "teacher");
            var v2 = fixture.submit.saveProduct(request(side, asset + 1, old.getId()), "teacher");
            var same = fixture.submit.saveProduct(request(side, asset, null), "teacher");
            assertEquals(old.getId(), same.getId());
            assertEquals(old.getId(), keys.findResource("teacher", "PRODUCT", "file-" + asset));
            assertNull(keys.findResource("other", "PRODUCT", "file-" + asset));
            assertEquals(old.getId(), v2.getRootProductId());
            assertEquals(old.getId(), v2.getPreviousProductId());
            assertEquals(2, v2.getVersionNo());
            assertEquals(5, fixture.read(same).items().size());
            var latest = fixture.read(v2);
            assertEquals(side, latest.sourceVisibility());
            assertEquals("RED_APPENDIX", latest.answerLayout());
            assertEquals(List.of(13, 17, 18, 19), latest.items().stream().map(DeliveryView.Position::sourcePosition).toList());
            assertEquals("EXTERNAL_ROSTER", latest.template().binding());
            assertEquals("PARTIAL", latest.status());
            String changed = "SHOW".equals(side) ? "HIDE" : "SHOW";
            assertEquals(409, assertThrows(ServiceException.class,
                    () -> fixture.submit.saveProduct(request(changed, asset, null), "teacher")).getCode());
            assertEquals(side, fixture.read(old).sourceVisibility());
        }
    }

    private void verifyBindings(DeliveryBindings bindings) {
        db.update("INSERT INTO kb_experience_version(id,experience_id,version_no,definition_hash) VALUES(70,40,1,?)",
                DeliveryFixture.HASH);
        db.update("INSERT INTO kb_experience_product_binding(product_id,experience_id,template_version_id,state)"
                + " VALUES(15,40,70,'BOUND'),(16,40,70,'EXCLUDED')");
        db.update("INSERT INTO kb_render_job(id,template_version_id) VALUES(9,70)");
        assertEquals("MANUAL", bindings.forFile(15L, null).get(0).binding());
        assertEquals("70", bindings.forFile(15L, null).get(0).templateVersionId());
        assertTrue(bindings.forFile(16L, null).isEmpty());
        assertEquals("FROZEN", bindings.forFile(16L, 9L).get(0).binding());
    }

    private int count(String table) {
        return db.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }

    private void fixture(Connection conn) throws Exception {
        var tables = new ArrayList<String>();
        for (String table : List.of("kb_product", "kb_agent_submission", "kb_product_question")) {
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
        for (String projection : List.of("kb_experience_version id,experience_id,version_no,definition_hash",
                "kb_render_job id,template_version_id")) {
            var parts = projection.split(" ");
            db.execute("CREATE TEMPORARY TABLE " + parts[0] + " AS SELECT " + parts[1] + " FROM " + parts[0] + " WHERE FALSE");
            tables.add(parts[0]);
        }
        // The development schema predates the production manual-binding table.
        // Project only its verified columns used in this read, preserving key and nullability.
        db.execute("""
                CREATE TEMPORARY TABLE kb_experience_product_binding(
                   experience_id BIGINT NOT NULL, product_id BIGINT NOT NULL,
                   template_version_id BIGINT NULL, state VARCHAR(16) NOT NULL,
                   PRIMARY KEY(experience_id,product_id), INDEX(template_version_id)) ENGINE=InnoDB
                """);
        tables.add("kb_experience_product_binding");
        for (String table : tables) {
            try (var s = conn.createStatement(); var rows = s.executeQuery("SHOW CREATE TABLE " + table)) {
                assertTrue(rows.next() && rows.getString(2).startsWith("CREATE TEMPORARY TABLE "));
            }
        }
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
