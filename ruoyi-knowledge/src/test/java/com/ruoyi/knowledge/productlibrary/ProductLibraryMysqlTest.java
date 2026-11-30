package com.ruoyi.knowledge.productlibrary;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import com.github.pagehelper.PageInterceptor;
import com.ruoyi.common.core.domain.entity.SysUser;
import com.ruoyi.common.core.domain.model.LoginUser;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.domain.KbProduct;
import com.ruoyi.knowledge.productlibrary.mapper.ProductLibraryMapper;
import com.ruoyi.knowledge.productlibrary.mapper.ProductLibraryPointMapper;
import com.ruoyi.knowledge.service.IKbCatalogService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.plugin.*;
import org.apache.ibatis.session.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.support.TransactionTemplate;

/** MySQL-only fixtures; the URL guard excludes the production tunnel and databases. */
@EnabledIfEnvironmentVariable(named="KB_PRODUCT_LIBRARY_TEST_JDBC_URL", matches=".+")
class ProductLibraryMysqlTest {
    static final AtomicLong IDS = new AtomicLong(System.currentTimeMillis() * 100);
    JdbcTemplate jdbc;
    ProductLibraryMapper mapper;
    ProductLibraryQueryService queries;
    ProductLibraryWriteService writes;
    ProductLibraryRegistrar registrar;
    ProductLibraryRelationService relations;
    TransactionTemplate tx;
    Counter counter;
    String prefix;
    @BeforeEach void setup() throws Exception {
        String url = System.getenv("KB_PRODUCT_LIBRARY_TEST_JDBC_URL");
        assertTrue(url.matches("jdbc:mysql://127\\.0\\.0\\.1:13308/prd015_library_[A-Za-z0-9_]+(?:\\?.*)?"));
        var ds = new DriverManagerDataSource(url, "root", ""); jdbc = new JdbcTemplate(ds);
        fixture();
        var factory = new SqlSessionFactoryBean(); factory.setDataSource(ds);
        var config = new org.apache.ibatis.session.Configuration(); config.setMapUnderscoreToCamelCase(false);
        factory.setConfiguration(config); counter = new Counter();
        var page = new PageInterceptor(); var props = new Properties(); props.setProperty("helperDialect", "mysql");
        props.setProperty("supportMethodsArguments", "true"); props.setProperty("reasonable", "false"); page.setProperties(props);
        factory.setPlugins(counter, page); factory.setMapperLocations(new ClassPathResource("mapper/knowledge/productlibrary/ProductLibraryMapper.xml"), new ClassPathResource("mapper/knowledge/productlibrary/ProductLibraryPointMapper.xml"));
        mapper = new SqlSessionTemplate(factory.getObject()).getMapper(ProductLibraryMapper.class);
        var manager = new DataSourceTransactionManager(ds); tx = new TransactionTemplate(manager);
        queries = new ProductLibraryQueryService(mapper, mock(IKbCatalogService.class), new SqlSessionTemplate(factory.getObject()).getMapper(ProductLibraryPointMapper.class));
        writes = new ProductLibraryWriteService(mapper, queries); registrar = new ProductLibraryRegistrar(mapper, writes);
        relations = new ProductLibraryRelationService(mapper); prefix = "library-test-" + IDS.incrementAndGet(); login();
    }
    @AfterEach void clear() { SecurityContextHolder.clearContext(); }
    @Test void primaryPaginationIsNotTruncatedAndAssociationQueriesStayConstant() {
        for (int i = 0; i < 24; i++) { long id = file("STUDENT", "MATH", null, null, 1); local(id); }
        var q = query(); q.setPageSize(10); counter.count.set(0); var ten = queries.list(q); int first = counter.count.get();
        q.setPageSize(20); counter.count.set(0); var twenty = queries.list(q); int second = counter.count.get();
        assertEquals(24, ten.total()); assertEquals(10, ten.rows().size()); assertEquals(20, twenty.rows().size());
        assertEquals(first, second); assertEquals(3, first);
        q.setPageNum(3); assertTrue(queries.list(q).rows().isEmpty()); assertEquals(24, queries.list(q).total());
        q.setPageSize(101); assertThrows(ServiceException.class, () -> queries.list(q));
    }
    @Test void teacherCoursewareIsPrimaryButAnUnmatchedAnswerNeverBecomesAWork() {
        long teacher = file("TEACHER", "SCIENCE", null, null, 1); jdbc.update("UPDATE kb_product_profile SET resource_type='COURSEWARE',catalog_status='DRAFT' WHERE product_id=?", teacher); local(teacher);
        assertEquals("COURSEWARE", queries.detail(mapper.workByRoot(teacher).id).resourceType());
        long answer = file("ANSWER_ONLY", "MATH", null, null, 1); local(answer); assertNull(mapper.workByRoot(answer));
        assertThrows(ServiceException.class, () -> register("orphan", null, null, answer, List.of(input(answer, "MAIN"))));
        assertEquals(1, queries.list(query()).total());
    }
    @Test void fixedCompositionPreservesHistoryAndAllowsAnswerOnlyCorrection() {
        long main = file("STUDENT", "MATH", null, null, 1); long a1 = file("INLINE_ANSWER", "MATH", null, null, 1);
        var v1 = register("pair-one", null, null, main, List.of(input(main, "MAIN"), input(a1, "ANSWER_INLINE")));
        String oldVersion = v1.currentVersion().id(); var answer = v1.currentVersion().files().stream().filter(f -> f.role().equals("ANSWER_INLINE")).findFirst().orElseThrow();
        String mainMember = v1.currentVersion().files().stream().filter(f -> f.role().equals("MAIN")).findFirst().orElseThrow().id(); assertEquals(mainMember, answer.answerForId());
        long a2 = file("INLINE_ANSWER", "MATH", null, a1, 2);
        var v2 = register("pair-two", v1.id(), v1.rowVersion(), main, List.of(input(main, "MAIN"), input(a2, "ANSWER_INLINE")));
        assertEquals(2, v2.currentVersion().versionNo()); assertEquals(String.valueOf(main), v2.currentVersion().files().get(0).productId());
        assertTrue(queries.version(v1.id(), oldVersion).files().stream().anyMatch(f -> f.productId().equals(String.valueOf(a1))));
        var duplicate = register("pair-two", v1.id(), v1.rowVersion(), main, List.of(input(main, "MAIN"), input(a2, "ANSWER_INLINE")));
        assertEquals(v2.currentVersion().id(), duplicate.currentVersion().id());
        assertThrows(ServiceException.class, () -> register("pair-two", v1.id(), v1.rowVersion(), main, List.of(input(main, "MAIN"))));
        assertThrows(ServiceException.class, () -> register("stale", v1.id(), v1.rowVersion(), main, List.of(input(main, "MAIN"))));
        var q = query(); q.setContainsRole("ANSWER_INLINE"); assertEquals(1, queries.list(q).total());
        assertEquals(2, queries.detail(v1.id()).currentVersion().files().size());
        local(main); assertEquals(v2.currentVersion().id(), queries.detail(v1.id()).currentVersion().id());
    }
    @Test void currentInlineAnswerKeepsItsWorkReadableButNeverResurrectsAnOlderVersion() {
        long main = file("STUDENT", "MATH", null, null, 1);
        long inline = file("INLINE_ANSWER", "MATH", null, null, 3);
        long answer = file("ANSWER_ONLY", "MATH", null, null, 1);
        var work = register("fallback", null, null, main,
                List.of(input(main, "MAIN"), input(inline, "ANSWER_INLINE"), input(answer, "ANSWER_ONLY")));
        var version = work.currentVersion();
        var primary = version.files().get(0);
        var explanation = version.files().stream().filter(f -> f.role().equals("ANSWER_INLINE")).findFirst().orElseThrow();
        assertEquals(primary.id(), explanation.answerForId());
        assertEquals(String.valueOf(main), queries.list(query()).rows().get(0).mainProductId());
        jdbc.update("UPDATE kb_asset SET status='FAILED' WHERE asset_id=?", main);

        var page = queries.list(query());
        assertEquals(1, page.total());
        assertEquals(work.id(), page.rows().get(0).id());
        assertEquals(version.id(), page.rows().get(0).currentVersionId());
        var detail = queries.detail(work.id());
        assertFalse(detail.currentVersion().files().get(0).available());
        assertThrows(ServiceException.class, () -> queries.file(work.id(), primary.id()));
        assertEquals(explanation, queries.file(work.id(), explanation.id()));

        long nextMain = file("STUDENT", "MATH", null, main, 2);
        var revised = register("fallback-next", work.id(), work.rowVersion(), nextMain,
                List.of(input(nextMain, "MAIN"), input(answer, "ANSWER_ONLY")));
        assertNotEquals(version.id(), revised.currentVersion().id());
        assertEquals(version.id(), queries.version(work.id(), version.id()).id());
        jdbc.update("UPDATE kb_asset SET status='FAILED' WHERE asset_id=?", nextMain);
        assertEquals(0, queries.list(query()).total());
        assertThrows(ServiceException.class, () -> queries.detail(work.id()));
    }
    @Test void sameKeyRaceCreatesExactlyOneWorkAndVersion() throws Exception {
        long main = file("STUDENT", "MATH", null, null, 1); var start = new CountDownLatch(1); var pool = Executors.newFixedThreadPool(2);
        try {
            var a = pool.submit(() -> { start.await(); return automatic(main, "race"); });
            var b = pool.submit(() -> { start.await(); return automatic(main, "race"); }); start.countDown();
            assertEquals(a.get().id(), b.get().id());
            assertEquals(1, mapper.workByRoot(main).currentVersionNo);
            assertEquals(1L, jdbc.queryForObject("SELECT COUNT(*) FROM kb_product_work_version WHERE work_id=?", Long.class, mapper.workByRoot(main).id));
        } finally { pool.shutdownNow(); }
    }
    @Test void crossSubjectWrongQuestionListsAndUnavailableFilesAreRejected() {
        long main = file("STUDENT", "MATH", null, null, 1); long wrongSubject = file("INLINE_ANSWER", "SCIENCE", null, null, 1);
        assertThrows(ServiceException.class, () -> register("cross-subject", null, null, main, List.of(input(main, "MAIN"), input(wrongSubject, "ANSWER_INLINE"))));
        long answer = file("INLINE_ANSWER", "MATH", null, null, 1);
        jdbc.update("INSERT INTO kb_product_question VALUES(?,1,1,1,?)", main, "a".repeat(64));
        jdbc.update("INSERT INTO kb_product_question VALUES(?,1,2,1,?)", answer, "b".repeat(64));
        assertThrows(ServiceException.class, () -> register("wrong-questions", null, null, main, List.of(input(main, "MAIN"), input(answer, "ANSWER_INLINE"))));
        jdbc.update("UPDATE kb_asset SET status='FAILED' WHERE asset_id=?", main);
        assertThrows(ServiceException.class, () -> register("not-ready", null, null, main, List.of(input(main, "MAIN"))));
        assertNull(mapper.workByRoot(main));
    }
    @Test void renderCompletionRequiresSucceededFullOutputSetAndMixedJobsAreRejected() {
        long j1 = render("FAILED"); long m1 = file("STUDENT", "MATH", j1, null, 1); long a1 = file("INLINE_ANSWER", "MATH", j1, null, 1);
        assertThrows(ServiceException.class, () -> tx.executeWithoutResult(s -> registrar.registerRender(j1, List.of()))); assertNull(mapper.workByRoot(m1));
        jdbc.update("UPDATE kb_render_job SET status='SUCCEEDED' WHERE id=?", j1);
        tx.executeWithoutResult(s -> registrar.registerRender(j1, List.of()));
        assertEquals(2, queries.detail(mapper.workByRoot(m1).id).currentVersion().files().size());
        long partial = render("SUCCEEDED"); long pm = file("STUDENT", "MATH", partial, null, 1);
        assertThrows(ServiceException.class, () -> tx.executeWithoutResult(s -> registrar.registerRender(partial, List.of()))); assertNull(mapper.workByRoot(pm));
        long j2 = render("SUCCEEDED"); long m2 = file("STUDENT", "MATH", j2, null, 1); long a2 = file("INLINE_ANSWER", "MATH", j2, null, 1);
        tx.executeWithoutResult(s -> registrar.registerRender(j2, List.of()));
        assertThrows(ServiceException.class, () -> tx.executeWithoutResult(s -> registrar.registerCompleted(List.of(m1, a2))));
        tx.executeWithoutResult(s -> registrar.registerCompleted(List.of(m1, a1)));
    }
    @Test void relatedAndDerivedLinksPreserveExactBaseAndRejectCycles() {
        long a = file("STUDENT", "MATH", null, null, 1); long b = file("STUDENT", "MATH", null, null, 1); local(a); local(b);
        var wa = queries.detail(mapper.workByRoot(a).id); var wb = queries.detail(mapper.workByRoot(b).id);
        tx.executeWithoutResult(s -> relations.relate(wb.id(), new ProductLibraryModels.Relate("derived", wb.rowVersion(), wa.id(), "DERIVED", wa.currentVersion().id(), "actual revision")));
        assertEquals("SOURCE", queries.detail(wb.id()).related().get(0).direction());
        assertEquals("DERIVED", queries.detail(wa.id()).related().get(0).direction());
        assertThrows(ServiceException.class, () -> tx.executeWithoutResult(s -> relations.relate(wa.id(), new ProductLibraryModels.Relate("cycle", wa.rowVersion(), wb.id(), "DERIVED", wb.currentVersion().id(), "bad"))));
        assertThrows(ServiceException.class, () -> queries.file(wa.id(), wb.currentVersion().files().get(0).id()));
    }
    @Test void liveMetadataAndRetirementAreRespectedWithoutReclassifyingLegacyRows() {
        long id = file("TEACHER", "MATH", null, null, 1); local(id); var work = mapper.workByRoot(id);
        jdbc.update("UPDATE kb_product SET title=? WHERE id=?", prefix + " renamed", id);
        jdbc.update("UPDATE kb_product_profile SET resource_type='HANDOUT' WHERE product_id=?", id);
        assertEquals(prefix + " renamed", queries.detail(work.id).title()); assertEquals("OTHER", queries.detail(work.id).resourceType());
        assertEquals(1, queries.list(query()).total()); jdbc.update("UPDATE kb_product_profile SET catalog_status='RETIRED' WHERE product_id=?", id);
        assertEquals(0, queries.list(query()).total()); assertThrows(ServiceException.class, () -> queries.detail(work.id));
        assertEquals("TEACHER", jdbc.queryForObject("SELECT audience_role FROM kb_product_profile WHERE product_id=?", String.class, id));
    }
    @Test void explicitAnswerRehomePreservesFilesAndPreventsDualParentOrMetadataForgery() {
        long main = file("STUDENT", "MATH", null, null, 1);
        long teacher = file("TEACHER", "MATH", null, null, 1); local(teacher);
        String oldWork = mapper.workByRoot(teacher).id;
        var paired = register("rehome", null, null, main, List.of(input(main, "MAIN"), input(teacher, "ANSWER_INLINE")));
        assertEquals("ATTACHED", mapper.work(oldWork).state);
        assertThrows(ServiceException.class, () -> queries.detail(oldWork));
        assertEquals(1, queries.list(query()).total()); local(teacher); assertEquals("ATTACHED", mapper.work(oldWork).state);
        long anotherMain = file("STUDENT", "MATH", null, null, 1);
        assertThrows(ServiceException.class, () -> register("two-parents", null, null, anotherMain, List.of(input(anotherMain, "MAIN"), input(teacher, "ANSWER_INLINE"))));
        assertNull(mapper.workByRoot(anotherMain));
        var old = new KbProduct(); old.setId(teacher); var profile = new com.ruoyi.knowledge.catalog.KbCatalogProfile(); profile.setAudienceRole("TEACHER"); old.setProfile(profile);
        var changed = new KbProduct(); var proposed = new com.ruoyi.knowledge.catalog.KbCatalogProfile(); proposed.setAudienceRole("STUDENT"); changed.setProfile(proposed);
        assertThrows(ServiceException.class, () -> registrar.assertMetadataChange(old, changed));
        assertThrows(ServiceException.class, () -> registrar.assertFileNotReferenced(main));
        assertThrows(ServiceException.class, () -> registrar.assertFileNotReferenced(teacher));
        assertEquals(1L, jdbc.queryForObject("SELECT COUNT(*) FROM kb_product WHERE id=?", Long.class, teacher));
        assertEquals(2, paired.currentVersion().files().size());
    }
    @Test void oldRenderReplayCannotReplaceCurrentAndReconcileIsBoundedAndRepeatable() {
        long oldJob = render("SUCCEEDED"); long oldMain = file("STUDENT", "MATH", oldJob, null, 1); long oldAnswer = file("INLINE_ANSWER", "MATH", oldJob, null, 1);
        long newJob = render("SUCCEEDED"); long newMain = file("STUDENT", "MATH", newJob, oldMain, 2); file("INLINE_ANSWER", "MATH", newJob, oldAnswer, 2);
        tx.executeWithoutResult(s -> registrar.registerRender(newJob, List.of()));
        var work = mapper.workByRoot(oldMain); String current = work.currentVersionId;
        tx.executeWithoutResult(s -> registrar.registerRender(oldJob, List.of()));
        assertEquals(current, mapper.workByRoot(oldMain).currentVersionId);
        var manager = new DataSourceTransactionManager(jdbc.getDataSource());
        var migration = new ProductLibraryReconcileService(mapper, registrar, manager);
        var first = migration.reconcile(new ProductLibraryModels.Reconcile(String.valueOf(oldMain - 1), 2));
        assertTrue(first.processed() <= 2); assertEquals(current, mapper.workByRoot(oldMain).currentVersionId);
        migration.reconcile(new ProductLibraryModels.Reconcile(String.valueOf(oldMain - 1), 2));
        assertEquals(current, mapper.workByRoot(oldMain).currentVersionId);
        assertEquals(2, queries.detail(work.id).currentVersion().files().size());
    }
    @Test void explicitlyPairedUnknownCannotBeReplayedAsPrimaryAndExplicitAnswerCannotHideAsSource() {
        long main = file("STUDENT", "MATH", null, null, 1);
        long unknown = file("UNKNOWN", "MATH", null, null, 1);
        register("unknown-paired", null, null, main, List.of(input(main, "MAIN"), input(unknown, "ANSWER_INLINE")));
        local(unknown); assertNull(mapper.workByRoot(unknown));
        assertThrows(ServiceException.class, () -> register("unknown-as-main", null, null, unknown, List.of(input(unknown, "MAIN"))));
        assertNull(mapper.workByRoot(unknown));
        long answer = file("INLINE_ANSWER", "MATH", null, null, 1);
        assertThrows(ServiceException.class, () -> register("answer-as-source", null, null, main, List.of(input(main, "MAIN"), input(answer, "SOURCE"))));
    }
    @Test void concurrentAnswerAssignmentHasOnlyOnePrimaryOwner() throws Exception {
        long a = file("STUDENT", "MATH", null, null, 1); long b = file("STUDENT", "MATH", null, null, 1);
        long answer = file("UNKNOWN", "MATH", null, null, 1);
        var start = new CountDownLatch(1); var pool = Executors.newFixedThreadPool(2);
        try {
            var futures = List.of(a, b).stream().map(main -> pool.submit(() -> {
                login(); start.await();
                try { register("answer-race:" + main, null, null, main, List.of(input(main, "MAIN"), input(answer, "ANSWER_INLINE"))); return true; }
                catch (ServiceException conflict) { assertEquals(409, conflict.getCode()); return false; }
                finally { SecurityContextHolder.clearContext(); }
            })).toList();
            start.countDown(); assertNotEquals(futures.get(0).get(), futures.get(1).get());
            assertEquals(1, mapper.bindings(List.of(answer)).stream().filter(binding -> binding.role.equals("ANSWER_INLINE")).count());
        } finally { pool.shutdownNow(); }
    }
    ProductLibraryQuery query() { var q = new ProductLibraryQuery(); q.setTitle(prefix); return q; }
    ProductLibraryModels.FileInput input(long id, String role) { return new ProductLibraryModels.FileInput(String.valueOf(id), role, 5); }
    ProductLibraryModels.WorkDetail register(String key, String work, String expected, long main, List<ProductLibraryModels.FileInput> files) {
        return tx.execute(s -> writes.register(new ProductLibraryModels.Register(prefix + ":" + key, work, expected, String.valueOf(main), files, "Fixture explicitly checked pairing")));
    }
    ProductLibraryModels.WorkDetail automatic(long id, String key) {
        return tx.execute(s -> writes.registerAutomatic(new ProductLibraryModels.Register(prefix + ":" + key, null, null, String.valueOf(id), List.of(input(id, "MAIN")), "fixture"), "test"));
    }
    void local(long id) { var product = new KbProduct(); product.setId(id); tx.executeWithoutResult(s -> registrar.registerLocal(product)); }
    long file(String role, String subject, Long job, Long root, int version) {
        long id = IDS.incrementAndGet(); String output = job == null ? null : "STUDENT".equals(role) ? "STUDENT" : "INLINE_ANSWER".equals(role) ? "INLINE_ANSWER" : "ANSWER_ONLY";
        jdbc.update("INSERT INTO kb_asset(asset_id,original_name,content_type,file_size,sha256,status) VALUES(?,?,?,100,?,'READY')", id, id + ".pdf", "application/pdf", "0".repeat(64));
        jdbc.update("INSERT INTO kb_product(id,title,asset_id,root_product_id,version_no,render_job_id,render_output_key,create_by) VALUES(?,?,?,?,?,?,?,'test')", id, prefix + " - 学生版", id, root == null ? id : root, version, job, output);
        jdbc.update("INSERT INTO kb_product_profile(product_id,subject,resource_type,audience_role,catalog_status) VALUES(?,?,'WORKSHEET',?,'DRAFT')", id, subject, role); return id;
    }
    long render(String state) { long id = IDS.incrementAndGet(); jdbc.update("INSERT INTO kb_render_job VALUES(?,?,?)", id, state, "{\"request\":{\"outputRoles\":[\"STUDENT\",\"INLINE_ANSWER\"]}}"); return id; }
    void login() {
        var user = new SysUser(); user.setUserId(1L); user.setUserName("test"); var login = new LoginUser(1L, 1L, user, Set.of("*:*:*"));
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(login, null, List.of()));
    }
    void fixture() throws Exception {
        for (String sql : List.of(
                "CREATE TABLE IF NOT EXISTS kb_asset(asset_id BIGINT PRIMARY KEY,original_name VARCHAR(500),content_type VARCHAR(160),file_size BIGINT,sha256 CHAR(64),status VARCHAR(24))",
                "CREATE TABLE IF NOT EXISTS kb_product(id BIGINT PRIMARY KEY,title VARCHAR(300),asset_id BIGINT,root_product_id BIGINT,version_no INT,render_job_id BIGINT,render_output_key VARCHAR(32),create_by VARCHAR(64))",
                "CREATE TABLE IF NOT EXISTS kb_product_profile(product_id BIGINT PRIMARY KEY,subject VARCHAR(40),resource_type VARCHAR(40),audience_role VARCHAR(32),catalog_status VARCHAR(24))",
                "CREATE TABLE IF NOT EXISTS kb_product_question(product_id BIGINT,seq INT,question_id BIGINT,question_row_version BIGINT,stem_hash CHAR(64),PRIMARY KEY(product_id,seq))",
                "CREATE TABLE IF NOT EXISTS kb_client_result_file(product_id BIGINT,page_count INT)",
                "CREATE TABLE IF NOT EXISTS kb_render_job(id BIGINT PRIMARY KEY,status VARCHAR(24),config_snapshot_json JSON)",
                "CREATE TABLE IF NOT EXISTS kb_product_outline_scope(id BIGINT PRIMARY KEY,product_id BIGINT,outline_id BIGINT,scope_kind VARCHAR(32))",
                "CREATE TABLE IF NOT EXISTS kb_outline(id BIGINT,subject VARCHAR(40),textbook_version VARCHAR(40),grade VARCHAR(20),term VARCHAR(20))",
                "CREATE TABLE IF NOT EXISTS kb_product_kp(product_id BIGINT,kp_id BIGINT)")) { jdbc.execute(sql); }
        String ddl = Files.readString(Path.of("../sql/knowledge-product-library-20261107.sql"));
        for (String sql : ddl.split(";")) { if (!sql.isBlank()) { jdbc.execute(sql); } }
    }
    @Intercepts({@Signature(type=Executor.class, method="query", args={MappedStatement.class,Object.class,RowBounds.class,ResultHandler.class}), @Signature(type=Executor.class, method="query", args={MappedStatement.class,Object.class,RowBounds.class,ResultHandler.class,org.apache.ibatis.cache.CacheKey.class,org.apache.ibatis.mapping.BoundSql.class})})
    public static final class Counter implements Interceptor {
        final AtomicInteger count = new AtomicInteger();
        @Override public Object intercept(Invocation invocation) throws Throwable { count.incrementAndGet(); return invocation.proceed(); }
    }
}
