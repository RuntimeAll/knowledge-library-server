package com.ruoyi.knowledge.productlibrary;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.ruoyi.common.core.domain.entity.SysUser;
import com.ruoyi.common.core.domain.model.LoginUser;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.catalog.ProductResourceTypes;
import com.ruoyi.knowledge.clientpreference.ClientPreferenceModels;
import com.ruoyi.knowledge.clientpreference.ClientPreferenceService;
import com.ruoyi.knowledge.clientpreference.mapper.ClientPreferenceMapper;
import com.ruoyi.knowledge.productlibrary.mapper.ProductLibraryPointMapper;
import com.ruoyi.knowledge.service.IKbCatalogService;
import com.ruoyi.knowledge.service.impl.KnowledgeDictionary;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.core.io.ClassPathResource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

/** New taxonomy/owner defaults/hierarchical query contracts using the real MySQL mappings. */
class ProductLibraryClassificationMysqlTest extends ProductLibraryMysqlTest {
    ProductLibraryPointMapper pointMapper;
    ProductLibraryPointService pointService;
    ClientPreferenceService preferences;
    @Override void fixture() throws Exception {
        jdbc.execute("CREATE TABLE IF NOT EXISTS kb_product_outline_scope(id BIGINT PRIMARY KEY,product_id BIGINT,outline_id BIGINT,scope_kind VARCHAR(32))");
        super.fixture();
        for (String sql : List.of(
                "CREATE TABLE IF NOT EXISTS kb_kp(id BIGINT PRIMARY KEY,name VARCHAR(200),subject VARCHAR(40))",
                "CREATE TABLE IF NOT EXISTS kb_kp_edge(from_kp_id BIGINT,to_kp_id BIGINT,kind VARCHAR(30),PRIMARY KEY(from_kp_id,to_kp_id,kind))",
                "CREATE TABLE IF NOT EXISTS kb_kp_outline(kp_id BIGINT,outline_id BIGINT,PRIMARY KEY(kp_id,outline_id))",
                "CREATE TABLE IF NOT EXISTS kb_product_outline_scope_node(scope_id BIGINT,node_id BIGINT,PRIMARY KEY(scope_id,node_id))")) { jdbc.execute(sql); }
        String ddl = Files.readString(Path.of("../sql/knowledge-product-classification-preferences-20261107.sql"));
        jdbc.execute(ddl.substring(0, ddl.indexOf("UPDATE sys_dict_data")));
    }
    void services() throws Exception {
        var factory = new SqlSessionFactoryBean(); factory.setDataSource(jdbc.getDataSource());
        var config = new org.apache.ibatis.session.Configuration(); config.setMapUnderscoreToCamelCase(false); factory.setConfiguration(config);
        factory.setMapperLocations(new ClassPathResource("mapper/knowledge/productlibrary/ProductLibraryPointMapper.xml"),
                new ClassPathResource("mapper/knowledge/clientpreference/ClientPreferenceMapper.xml"));
        factory.setPlugins(counter);
        var session = new SqlSessionTemplate(factory.getObject()); pointMapper = session.getMapper(ProductLibraryPointMapper.class);
        pointService = new ProductLibraryPointService(pointMapper, mock(KnowledgeDictionary.class));
        preferences = new ClientPreferenceService(session.getMapper(ClientPreferenceMapper.class), mock(KnowledgeDictionary.class));
    }
    @Test void parentTypeMatchesAllChildrenAndHistoricalAliasesButResponsesHaveOneCanonicalField() {
        var codes = List.of("WORKSHEET", "WORKBOOK", "QUESTION_COLLECTION", "SPECIAL_PRACTICE", "DAILY_PRACTICE", "VARIANT_PRACTICE", "UNKNOWN", "HANDOUT", "OTHER", "LESSON_PLAN", "TEACHING_PLAN");
        for (String code : codes) { long id = file("STUDENT", "MATH", null, null, 1); jdbc.update("UPDATE kb_product_profile SET resource_type=? WHERE product_id=?", code, id); local(id); }
        var q = query(); q.setResourceType("WORKSHEET"); var worksheets = queries.list(q); assertEquals(6, worksheets.total());
        assertTrue(worksheets.rows().stream().noneMatch(w -> List.of("WORKBOOK", "QUESTION_COLLECTION").contains(w.resourceType())));
        q.setResourceType("SPECIAL_PRACTICE"); assertEquals(1, queries.list(q).total());
        q.setResourceType("OTHER"); assertEquals(3, queries.list(q).total());
        q.setResourceType("LESSON_PLAN"); assertEquals(2, queries.list(q).total()); assertEquals("TEACHING_PLAN", queries.list(q).rows().get(0).resourceType());
        assertTrue(ProductResourceTypes.options().resourceTypes().stream().noneMatch(o -> List.of("UNKNOWN", "ANSWER_EXPLANATION", "HANDOUT", "WORKBOOK").contains(o.value())));
        assertEquals(3, ProductResourceTypes.options().resourceTypes().get(0).children().size());
    }
    @Test void chapterScopeIncludesWholeBookAncestorsAndDescendantsButNotUnrelatedChapter() {
        long outline = IDS.incrementAndGet(); jdbc.update("INSERT INTO kb_outline VALUES(?,'MATH','RENJIAO','G4','FIRST')", outline);
        long parent = IDS.incrementAndGet(), child = IDS.incrementAndGet(), unrelated = IDS.incrementAndGet();
        var stub = mock(IKbCatalogService.class); doAnswer(inv -> { var q = (ProductLibraryQuery) inv.getArgument(1); q.setOutlineId(outline); q.setChapterAncestorIds(List.of(parent)); q.setChapterTargetIds(List.of(parent, child)); return null; }).when(stub).prepareQuery(eq("PRODUCT"), any());
        queries = new ProductLibraryQueryService(mapper, stub, mock(ProductLibraryPointMapper.class));
        for (String kind : List.of("WHOLE_BOOK", "PARENT", "CHILD", "UNRELATED")) {
            long id = file("STUDENT", "MATH", null, null, 1); local(id); long scope = IDS.incrementAndGet();
            jdbc.update("INSERT INTO kb_product_outline_scope VALUES(?,?,?,?)", scope, id, outline, kind.equals("WHOLE_BOOK") ? kind : "CHAPTERS");
            if (!kind.equals("WHOLE_BOOK")) { jdbc.update("INSERT INTO kb_product_outline_scope_node VALUES(?,?)", scope, kind.equals("PARENT") ? parent : kind.equals("CHILD") ? child : unrelated); }
        }
        var q = query(); q.setOutlineNodeId(parent); assertEquals(3, queries.list(q).total());
        assertEquals("SUBTREE", q.getChapterMatch());
    }
    @Test void knowledgePointPagesUseRealNestPathsAndScopedAncestorsAndParentFiltersIncludeDescendants() throws Exception {
        services(); long outline = IDS.incrementAndGet(); long root = point("Root"), child = point("Child"), leaf = point("Leaf");
        jdbc.update("INSERT INTO kb_kp_edge VALUES(?,?,'NEST'),(?,?,'NEST')", root, child, child, leaf);
        jdbc.update("INSERT INTO kb_kp_outline VALUES(?,?)", leaf, outline);
        for (int i = 0; i < 24; i++) { point("Paged" + i); }
        var q = new ProductLibraryPointQuery(); q.setSubject("MATH"); q.setKeyword(prefix); q.setPageSize(10);
        counter.count.set(0); var first = pointService.list(q); assertEquals(27, first.total()); assertEquals(10, first.rows().size()); assertEquals(3, counter.count.get());
        q.setPageSize(20); counter.count.set(0); assertEquals(20, pointService.list(q).rows().size()); assertEquals(3, counter.count.get());
        q.setKeyword(null); q.setOutlineId(String.valueOf(outline)); var scoped = pointService.list(q); assertEquals(1, scoped.total()); assertEquals(String.valueOf(root), scoped.rows().get(0).id()); assertTrue(scoped.rows().get(0).hasChildren());
        q.setKeyword("Leaf"); var found = pointService.list(q).rows().get(0); assertEquals(List.of(String.valueOf(root), String.valueOf(child), String.valueOf(leaf)), found.path().stream().map(ProductLibraryPointModels.PathItem::id).toList());
        q.setKeyword(null); q.setParentId(String.valueOf(child)); assertEquals(String.valueOf(leaf), pointService.list(q).rows().get(0).id());
        long product = file("STUDENT", "MATH", null, null, 1); local(product); jdbc.update("INSERT INTO kb_product_kp VALUES(?,?)", product, leaf);
        var products = query(); products.setKpId(root); assertEquals(1, queries.list(products).total());
    }
    @Test void preferencesAreDurableOwnerOnlyAndClearableWithRetryRecoveryAndStaleWritesRejected() throws Exception {
        services(); long user = IDS.incrementAndGet(); login(user);
        assertEquals("0", preferences.get().rowVersion());
        var saved = tx.execute(s -> preferences.update(new ClientPreferenceModels.Update("MATH", "人教版", "G4", "FIRST", "0")));
        assertEquals("RENJIAO", saved.textbookVersion()); assertEquals("1", saved.rowVersion());
        assertEquals(saved, tx.execute(s -> preferences.update(new ClientPreferenceModels.Update("MATH", "RENJIAO", "G4", "FIRST", "0"))));
        assertThrows(ServiceException.class, () -> tx.execute(s -> preferences.update(new ClientPreferenceModels.Update("SCIENCE", null, null, null, "0"))));
        login(user + 1); assertEquals("0", preferences.get().rowVersion()); assertNull(preferences.get().subject());
        tx.execute(s -> preferences.update(new ClientPreferenceModels.Update("SCIENCE", null, null, null, "0")));
        login(user); assertEquals("MATH", preferences.get().subject());
        var cleared = tx.execute(s -> preferences.update(new ClientPreferenceModels.Update("", "", "", "", "1"))); assertNull(cleared.subject()); assertEquals("2", cleared.rowVersion());
        services(); assertEquals(cleared, preferences.get());
        assertThrows(ServiceException.class, () -> tx.execute(s -> preferences.update(new ClientPreferenceModels.Update(null, null, "G10", null, "2"))));
    }
    @Test void twoDevicePreferenceWritesHaveExactlyOneWinner() throws Exception {
        services(); long user = IDS.incrementAndGet(); var start = new CountDownLatch(1); var pool = Executors.newFixedThreadPool(2);
        try {
            var futures = List.of("MATH", "SCIENCE").stream().map(subject -> pool.submit(() -> {
                login(user); start.await();
                try { tx.execute(s -> preferences.update(new ClientPreferenceModels.Update(subject, null, null, null, "0"))); return true; }
                catch (ServiceException conflict) { assertEquals(409, conflict.getCode()); return false; }
                finally { SecurityContextHolder.clearContext(); }
            })).toList(); start.countDown(); assertNotEquals(futures.get(0).get(), futures.get(1).get());
            login(user); assertEquals("1", preferences.get().rowVersion());
        } finally { pool.shutdownNow(); }
    }
    long point(String name) { long id = IDS.incrementAndGet(); jdbc.update("INSERT INTO kb_kp VALUES(?,?,'MATH')", id, prefix + name); return id; }
    void login(long id) { var user = new SysUser(); user.setUserId(id); user.setUserName("pref-test"); var principal = new LoginUser(id, null, user, Set.of()); SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(principal, null, List.of())); }
}
