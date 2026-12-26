package com.ruoyi.knowledge.personallibrary;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.personallibrary.LibraryModels.ShelfFolder;
import com.ruoyi.knowledge.personallibrary.LibraryModels.ShelfNode;
import com.ruoyi.knowledge.personallibrary.LibraryModels.ShelfType;
import com.ruoyi.knowledge.personallibrary.mapper.ShelfBrowseMapper;
import com.ruoyi.knowledge.personallibrary.mapper.ShelfBrowseMapper.Entry;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.springframework.core.io.ClassPathResource;

class ShelfCatalogTest {
    private final ShelfBrowseMapper mapper = mock(ShelfBrowseMapper.class);

    private static Entry facet(String id, String parent, String label, long count, long selected) {
        var entry = new Entry();
        entry.kind = parent == null ? "TYPE" : "FOLDER";
        entry.keyId = id;
        entry.parentKey = parent;
        entry.label = label;
        entry.population = count;
        entry.selected = selected;
        return entry;
    }

    @Test
    void queryUsesPageBoundariesAndGroupsBeforeTypeFilter() {
        var catalog = new ShelfCatalog(2, 6, "数学  TEST 数学", "subject:MATH", "WORKSHEET");
        var work = new Entry();
        work.kind = "WORK";
        work.keyId = "abc";
        work.versionId = "def";
        work.versionNo = 2;
        work.label = "数学 Test - 学生版";
        work.resourceType = "WORKSHEET";
        when(mapper.browse(6, 6, List.of("数学", "test"), "subject:MATH", "WORKSHEET"))
                .thenReturn(List.of(facet("subject:MATH", "", "数学", 44, 7),
                        facet("outline:3", "subject:MATH", "七上", 24, 6),
                        facet("outline:4", "subject:MATH", "八上", 8, 0),
                        facet("WORKSHEET", null, null, 7, 7), facet("HANDOUT", null, null, 4, 0), work));
        var works = catalog.fetch(mapper);
        assertEquals(1, works.size());
        assertEquals("数学 Test", works.get(0).title());
        var page = catalog.page(List.of());
        assertEquals(7, page.total());
        assertEquals(2, page.pageNum());
        assertEquals(List.of(new ShelfNode("subject:MATH", "数学")), page.path());
        assertEquals(List.of(new ShelfFolder("outline:3", "七上", 6)), page.folders());
        assertEquals(List.of(new ShelfType("ALL", "全部", 11), new ShelfType("WORKSHEET", "练习", 7),
                new ShelfType("HANDOUT", "讲义", 4)), page.types());
        assertTrue(page.siblings().isEmpty());
    }

    @Test
    void emptyLeafStillShowsBreadcrumbSiblingsAndSelectedType() {
        var catalog = new ShelfCatalog(1, 6, "absent", "outline:3", "WORKSHEET");
        when(mapper.browse(0, 6, List.of("absent"), "outline:3", "WORKSHEET"))
                .thenReturn(List.of(facet("subject:MATH", "", "数学", 32, 0),
                        facet("outline:3", "subject:MATH", "七上", 24, 0),
                        facet("outline:4", "subject:MATH", "八上", 8, 0)));
        assertTrue(catalog.fetch(mapper).isEmpty());
        var page = catalog.page(List.of());
        assertEquals(0, page.total());
        assertEquals(2, page.path().size());
        assertEquals(List.of(new ShelfFolder("outline:3", "七上", 24),
                new ShelfFolder("outline:4", "八上", 8)), page.siblings());
        assertEquals(List.of(new ShelfType("ALL", "全部", 0), new ShelfType("WORKSHEET", "练习", 0)), page.types());
        assertTrue(page.folders().isEmpty());
    }

    @Test
    void boundsAndRemovedDirectoryAreHandledExplicitly() {
        assertThrows(ServiceException.class, () -> new ShelfCatalog(0, 6, "", "", ""));
        assertThrows(ServiceException.class, () -> new ShelfCatalog(1, 101, "", "", ""));
        assertThrows(ServiceException.class, () -> new ShelfCatalog(1, 6, "x".repeat(301), "", ""));
        assertThrows(ServiceException.class, () -> new ShelfCatalog(1, 6, "", "removed", "").fetch(mapper));
        var cat = new ShelfCatalog(Integer.MAX_VALUE, 100, "", "", "ALL");
        cat.fetch(mapper);
        verify(mapper).browse(214748364600L, 100, List.of(), "", "");
    }

    @Test
    void mapperResolvesVisibleSqlAndBindsUntrustedTerms() throws Exception {
        var factory = new SqlSessionFactoryBean();
        factory.setDataSource(mock(javax.sql.DataSource.class));
        factory.setMapperLocations(new ClassPathResource("mapper/knowledge/personallibrary/ShelfBrowseMapper.xml"),
                new ClassPathResource("mapper/knowledge/productlibrary/ProductLibraryMapper.xml"));
        var config = factory.getObject().getConfiguration();
        var statement = config.getMappedStatement(ShelfBrowseMapper.class.getName() + ".browse");
        var sql = statement.getBoundSql(Map.of("offset", 6L, "limit", 6, "terms", List.of("' OR 'x'='x", "七上"),
                "folder", "subject:MATH", "resource", "WORKSHEET")).getSql();
        assertTrue(sql.contains("LIMIT ? OFFSET ?"));
        assertTrue(sql.contains("w.state='ACTIVE'"));
        assertTrue(sql.contains("ORDER BY updated_at DESC,id DESC"));
        assertFalse(sql.contains("OR 'x'='x"));
        assertFalse(sql.contains("subject:MATH"));
    }
}
