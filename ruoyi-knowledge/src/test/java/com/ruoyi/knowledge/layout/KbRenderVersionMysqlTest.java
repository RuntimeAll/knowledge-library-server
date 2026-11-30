package com.ruoyi.knowledge.layout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.pagehelper.Page;
import com.github.pagehelper.PageHelper;
import com.github.pagehelper.PageInterceptor;
import com.ruoyi.knowledge.mapper.KbLayoutMapper;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/** Runs the production mapper and PageHelper on a connection-scoped temporary test table. */
@EnabledIfEnvironmentVariable(named = "KB_RENDER_VERSION_TEST_JDBC", matches = ".+")
class KbRenderVersionMysqlTest {
    @Test
    void versionAndActorFilterBeforeServerPagination() throws Exception {
        String url = System.getenv("KB_RENDER_VERSION_TEST_JDBC");
        assertTrue(url.matches("jdbc:mysql://127\\.0\\.0\\.1:23308/kb_development(?:\\?.*)?"),
                "Use only the prepared isolated database");
        var datasource = new SingleConnectionDataSource(url, System.getenv("KB_RENDER_VERSION_TEST_USER"),
                System.getenv("KB_RENDER_VERSION_TEST_PASSWORD"), true);
        try {
            var jdbc = new JdbcTemplate(datasource);
            jdbc.execute("""
                    CREATE TEMPORARY TABLE kb_render_job (
                        id BIGINT PRIMARY KEY, row_version BIGINT, template_version_id BIGINT, actor_user_id BIGINT,
                        idempotency_key VARCHAR(128), request_hash CHAR(64), material_id BIGINT,
                        material_row_version BIGINT, renderer_fingerprint VARCHAR(64), status VARCHAR(16),
                        retry_count INT, error_code VARCHAR(64), error_message TEXT, create_by VARCHAR(64),
                        create_time DATETIME, update_time DATETIME
                    )
                    """);
            jdbc.update("""
                    INSERT INTO kb_render_job(id, template_version_id, actor_user_id, status) VALUES
                        (11,9007199254740993,3,'SUCCEEDED'),(12,9007199254740993,3,'SUCCEEDED'),
                        (13,9007199254740994,3,'SUCCEEDED'),(14,9007199254740993,4,'SUCCEEDED'),
                        (15,9007199254740993,3,'FAILED')
                    """);
            var mapper = mapper(datasource);
            var query = new KbRenderJob();
            query.setTemplateVersionId(9007199254740993L);
            query.setActorUserId(3L);
            query.setStatus("SUCCEEDED");
            assertPage(mapper, query, 1, 12L, 2);
            assertPage(mapper, query, 2, 11L, 2);
            query.setActorUserId(4L);
            assertPage(mapper, query, 1, 14L, 1);
            query.setTemplateVersionId(null);
            query.setActorUserId(3L);
            assertPage(mapper, query, 1, 13L, 3);
        } finally {
            PageHelper.clearPage();
            datasource.destroy();
        }
    }

    private KbLayoutMapper mapper(SingleConnectionDataSource datasource) throws Exception {
        var factory = new SqlSessionFactoryBean();
        factory.setDataSource(datasource);
        factory.setMapperLocations(new ClassPathResource("mapper/knowledge/KbLayoutMapper.xml"));
        var interceptor = new PageInterceptor();
        var props = new Properties();
        props.setProperty("helperDialect", "mysql");
        interceptor.setProperties(props);
        factory.setPlugins(interceptor);
        return new SqlSessionTemplate(factory.getObject()).getMapper(KbLayoutMapper.class);
    }

    private void assertPage(KbLayoutMapper mapper, KbRenderJob query, int number, long id, long total) {
        PageHelper.startPage(number, 1);
        var rows = mapper.jobs(query);
        assertEquals(total, ((Page<?>) rows).getTotal());
        assertEquals(1, rows.size());
        assertEquals(id, rows.get(0).getId());
    }
}
