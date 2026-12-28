package com.ruoyi.knowledge.mapper;

import com.github.pagehelper.Page;
import com.github.pagehelper.PageHelper;
import com.github.pagehelper.PageInterceptor;
import com.ruoyi.knowledge.domain.KbQuestion;
import com.ruoyi.knowledge.dto.KbKpOutlineRow;
import com.ruoyi.knowledge.dto.KbQuestionQuery;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.cache.CacheKey;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.executor.resultset.DefaultResultSetHandler;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.mapping.ParameterMapping;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.ResultHandler;
import org.apache.ibatis.session.RowBounds;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.rowset.CachedRowSet;
import javax.sql.rowset.RowSetMetaDataImpl;
import javax.sql.rowset.RowSetProvider;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.sql.Types;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class KbQuestionBatchMapperTest {
    private Configuration configuration;

    @BeforeEach
    void parse() throws Exception {
        configuration = new Configuration();
        for (String name : List.of("Review", "Question", "Kp", "Occurrence")) {
            String resource = "mapper/knowledge/Kb" + name + "Mapper.xml";
            try (var input = getClass().getClassLoader().getResourceAsStream(resource)) {
                assertNotNull(input);
                new XMLMapperBuilder(input, configuration, resource, configuration.getSqlFragments()).parse();
            }
        }
    }

    @Test
    void deliveryLockProjectsSameLiveRevisionAsQuestionRead() {
        String sql = configuration.getMappedStatement(KbQuestionMapper.class.getName() + ".lockDeliveryQuestions")
                .getBoundSql(Map.of("ids", List.of(9L, 10L))).getSql().replaceAll("\\s+", " ");
        assertTrue(sql.contains("SELECT h.current_revision_id FROM kb_question_content h"));
        assertTrue(sql.contains("h.public_question_id=kb_question.id) AS content_revision_id"));
        assertTrue(sql.contains("ORDER BY id FOR UPDATE"));
    }

    @Test
    void questionListExamIdentityRemainsUnscopedAndRequiresCurrentVerifiedStem() {
        KbQuestionQuery query = new KbQuestionQuery(); query.setExamSourceId(7L); query.setWrongSourceId(8L);
        String sql = statement("KbQuestionMapper.selectList").getBoundSql(query).getSql().replaceAll("\\s+", " ");
        String identity = sql.substring(0, sql.indexOf(") AS is_real_exam"));
        assertTrue(identity.contains("kb_verified_exam_source"));
        assertTrue(identity.contains("exam_qs.matched_stem_hash=kb_question.stem_hash"));
        assertTrue(identity.contains("kb_question.content_kind='EXERCISE'"));
        assertTrue(identity.contains("exam_s.source_kind='EXAM'"));
        assertFalse(identity.contains("?"), "List scope must not change the global real-exam identity");
        assertTrue(sql.contains("vqs.source_id=?"));
        assertTrue(sql.contains("wqs.source_id=?"));
    }

    @Test
    void normalListAndItsPageHelperCountReadApprovalsBeforeLookingUpQuestionRows() {
        KbQuestionQuery query = new KbQuestionQuery();
        query.setPurpose("NORMAL");
        query.setApprovalJson("[]");
        query.setQuery("面积");
        query.setMatchMode("CONTAINS");
        query.setIds(List.of(9L, 3L));
        var bound = statement("KbQuestionMapper.selectList").getBoundSql(query);
        String join = "STRAIGHT_JOIN kb_question ON kb_question.id=a.question_id AND kb_question.row_version=a.row_version";
        String sql = bound.getSql().replaceAll("\\s+", " ");
        assertTrue(sql.contains(") AS is_real_exam FROM JSON_TABLE(?"));
        assertTrue(sql.contains(join));
        assertTrue(sql.contains("kb_question.status='READY' AND JSON_LENGTH(a.facts)"));
        assertTrue(sql.contains("NOT EXISTS(SELECT 1 FROM JSON_TABLE(a.facts"));
        assertTrue(sql.contains("stem_text LIKE"));
        assertTrue(sql.endsWith("ORDER BY id DESC"));
        assertEquals(1, sql.split("JSON_TABLE\\(\\?", -1).length - 1);

        var count = assertMatchingCountScope(query);
        assertTrue(count.getSql().replaceAll("\\s+", " ").startsWith("SELECT COUNT(*) FROM JSON_TABLE(?"));
        var properties = count.getParameterMappings().stream().map(ParameterMapping::getProperty).toList();
        assertEquals("approvalJson", properties.get(0));
        assertEquals("escapedQuery", properties.get(properties.size() - 1));
    }

    @Test
    void termAloneFiltersTheSameScopeForRowsAndCount() {
        var query = new KbQuestionQuery();
        query.setTerm("FIRST");
        var count = assertMatchingCountScope(query);
        var predicates = count.getSql().replaceAll("\\s+", " ");
        var names = count.getParameterMappings().stream().map(ParameterMapping::getProperty).toList();
        assertTrue(predicates.contains("$.metadata.chapterRefs[*]"));
        assertTrue(predicates.contains("JOIN kb_kp_outline ko ON ko.kp_id=qk.kp_id"));
        assertTrue(predicates.contains("o.status='CONFIRMED'"));
        assertEquals(List.of("term", "term", "term"), names);
    }

    @Test
    void textbookAndChapterConstraintsApplyToTheSameOutline() {
        var query = new KbQuestionQuery();
        query.setOutlineId(1L);
        query.setOutlineNodeId(2L);
        query.setStage("JUNIOR");
        query.setGrade("G8");
        query.setTerm("SECOND");
        query.setTextbookVersion("ZHEJIAO");
        var count = assertMatchingCountScope(query);
        var predicates = count.getSql().replaceAll("\\s+", " ");
        var names = count.getParameterMappings().stream().map(ParameterMapping::getProperty).toList();
        assertTrue(predicates.contains("JOIN kb_outline_node n ON n.id=nk.node_id JOIN kb_outline o ON o.id=n.outline_id"));
        assertTrue(predicates.contains("o.grade IN ('G7','G8','G9') AND o.grade=? AND o.term=?"));
        assertFalse(predicates.contains("JOIN kb_kp_outline"));
        assertEquals(List.of("outlineId", "grade", "term", "textbookVersion", "outlineNodeId",
                "outlineId", "grade", "term", "textbookVersion", "outlineNodeId",
                "outlineId", "grade", "term", "textbookVersion", "outlineNodeId"), names);
    }

    @Test
    void pageHelperUsesMappedCountAndKeepsReturnedRowsAndTotal() throws Throwable {
        var executor = mock(Executor.class);
        when(executor.createCacheKey(any(), any(), any(), any())).thenAnswer(call -> new CacheKey());
        var interceptor = new PageInterceptor();
        var properties = new Properties();
        properties.setProperty("helperDialect", "mysql");
        interceptor.setProperties(properties);
        var query = new KbQuestionQuery();
        query.setPurpose("NORMAL");
        query.setApprovalJson("[{\"questionId\":\"9\",\"rowVersion\":\"1\",\"facts\":[]}]");
        var count = statement("KbQuestionMapper.selectList_COUNT");
        var list = statement("KbQuestionMapper.selectList");
        var row = new KbQuestion();
        row.setId(9L);
        when(executor.query(eq(count), same(query), any(), isNull(), any(), any(BoundSql.class))).thenReturn(List.of(1L));
        when(executor.query(eq(list), any(), any(), isNull(), any(), any(BoundSql.class))).thenReturn(List.of(row));
        var method = Executor.class.getMethod("query", MappedStatement.class, Object.class, RowBounds.class, ResultHandler.class);
        var invocation = new Invocation(executor, method, new Object[]{list, query, RowBounds.DEFAULT, null});
        PageHelper.startPage(1, 10).setReasonable(false);
        try {
            var page = assertInstanceOf(Page.class, interceptor.intercept(invocation));
            assertEquals(1, page.getTotal());
            assertEquals(List.of(row), page);
            var order = inOrder(executor);
            order.verify(executor).query(eq(count), same(query), any(), isNull(), any(), argThat(sql ->
                    sql.getSql().replaceAll("\\s+", " ").startsWith("SELECT COUNT(*) FROM JSON_TABLE(?")));
            order.verify(executor).query(eq(list), any(), any(), isNull(), any(), argThat(sql ->
                    sql.getSql().replaceAll("\\s+", " ").toUpperCase(Locale.ROOT).contains("ORDER BY ID DESC LIMIT ?")));
        } finally {
            PageHelper.clearPage();
        }
    }

    @Test
    void explicitFullTextAndMaintenanceKeepTheirExistingSearchPaths() {
        KbQuestionQuery query = new KbQuestionQuery();
        query.setPurpose("NORMAL");
        query.setApprovalJson("[]");
        query.setQuery("面积");
        query.setMatchMode("FULLTEXT");
        var mapped = statement("KbQuestionMapper.selectList");
        String fullText = mapped.getBoundSql(query).getSql().replaceAll("\\s+", " ");
        assertTrue(fullText.contains(") AS is_real_exam FROM kb_question WHERE"));
        assertTrue(fullText.contains("MATCH(stem_text) AGAINST(? IN NATURAL LANGUAGE MODE)"));
        assertTrue(fullText.contains("kb_question.status='READY' AND EXISTS( SELECT 1 FROM JSON_TABLE(?"));
        assertFalse(fullText.contains("STRAIGHT_JOIN"));
        assertEquals(List.of("approvalJson", "query"), assertMatchingCountScope(query).getParameterMappings()
                .stream().map(ParameterMapping::getProperty).toList());

        query.setPurpose("MAINTENANCE");
        String maintenance = mapped.getBoundSql(query).getSql().replaceAll("\\s+", " ");
        assertTrue(maintenance.contains("MATCH(stem_text) AGAINST(? IN NATURAL LANGUAGE MODE)"));
        assertFalse(maintenance.contains("JSON_TABLE"));
        assertFalse(maintenance.contains("STRAIGHT_JOIN"));
        assertEquals(List.of("query"), assertMatchingCountScope(query).getParameterMappings()
                .stream().map(ParameterMapping::getProperty).toList());
    }

    @Test
    void pureStemUsesV2TextAndLegacyFallbackBeforePagination() {
        var query = new KbQuestionQuery();
        query.setPurpose("MAINTENANCE");
        query.setMatchMode("PURE_STEM");
        query.setQuery("2024成都马拉松");
        query.setSubject("SCIENCE");
        query.setContentKind("EXERCISE");
        var count = assertMatchingCountScope(query);
        String sql = count.getSql().replaceAll("\\s+", " ");
        assertTrue(sql.contains("kb_question.status IN ('DRAFT', 'READY')"));
        assertTrue(sql.contains("COALESCE(NULLIF(kb_question.normalized_stem_text, ''), kb_question.stem_text)"));
        assertTrue(sql.contains("REGEXP_REPLACE("));
        assertFalse(sql.contains("2024成都马拉松"));
        assertEquals(List.of("query", "query", "query", "subject", "contentKind"),
                count.getParameterMappings().stream().map(ParameterMapping::getProperty).toList());
    }

    private BoundSql assertMatchingCountScope(KbQuestionQuery query) {
        var list = statement("KbQuestionMapper.selectList").getBoundSql(query);
        var count = statement("KbQuestionMapper.selectList_COUNT").getBoundSql(query);
        String listSql = list.getSql().replaceAll("\\s+", " ");
        String countSql = count.getSql().replaceAll("\\s+", " ");
        assertEquals("SELECT COUNT(*)" + listSql.substring(listSql.indexOf(" FROM ", listSql.indexOf("AS is_real_exam")),
                listSql.lastIndexOf(" ORDER BY id DESC")), countSql);
        assertEquals(list.getParameterMappings().stream().map(ParameterMapping::getProperty).toList(),
                count.getParameterMappings().stream().map(ParameterMapping::getProperty).toList());
        return count;
    }

    @Test
    void explicitQuestionChaptersAndFiveDifficultyLevelsShareTheCountScope() {
        var query = new KbQuestionQuery();
        query.setOutlineId(11L);
        query.setOutlineNodeId(23L);
        query.setDifficultyLevels(List.of(2, 4));
        var bound = assertMatchingCountScope(query);
        assertTrue(bound.getSql().contains("$.metadata.chapterRefs[*]"));
        assertTrue(bound.getSql().contains("n.outline_id=?"));
        assertTrue(bound.getSql().contains("n.id=?"));
        assertTrue(bound.getSql().contains("kb_outline_node_kp"));
        assertTrue(bound.getSql().replaceAll("\\s+", " ").contains("kb_question.difficulty_level ) IN"));
        assertThrows(com.ruoyi.common.exception.ServiceException.class, () -> query.setDifficultyLevels(List.of(2, 2)));
    }

    @Test
    void resolvedChapterSubtreeAppliesToBothChapterSourcesAndCount() {
        var query = new KbQuestionQuery();
        query.setOutlineId(18L);
        query.setOutlineNodeId(182L);
        query.useOutlineSubtree(List.of(182L, 183L, 184L));
        var direct = assertMatchingCountScope(query);
        assertTrue(direct.getSql().contains("n.id IN"));
        assertTrue(direct.getSql().contains("nk.node_id IN"));
        assertEquals(12, direct.getParameterMappings().size());

        query.setGrade("G8");
        var textbook = assertMatchingCountScope(query);
        assertEquals(3, textbook.getSql().split("n.id IN", -1).length - 1);

        query.useOutlineSubtree(List.of());
        assertEquals(3, assertMatchingCountScope(query).getSql().split("AND 1=0", -1).length - 1);
    }

    @Test
    void productChapterEvidenceOnlySupplementsTheAuthorizedDirectoryScope() {
        var query = new KbQuestionQuery();
        query.useProductChapterInference(true);
        assertFalse(assertMatchingCountScope(query).getSql().contains("kb_product_question"));

        query.setOutlineNodeId(25L);
        var sql = assertMatchingCountScope(query).getSql();
        assertTrue(sql.contains("pq.question_row_version=kb_question.row_version"));
        assertTrue(sql.contains("pq.stem_hash=kb_question.stem_hash"));
        assertTrue(sql.indexOf("WHERE qk.question_id=kb_question.id") < sql.indexOf("FROM kb_product_question linked"));
        assertTrue(sql.contains("0=1 OR MAX(candidates.from_product)=1"));
        assertFalse(sql.contains("LATERAL"));

        query.useProductChapterInference(false);
        assertFalse(assertMatchingCountScope(query).getSql().contains("kb_product_question"));
    }

    @Test
    void chapterTreeNeverWalksIntoADifferentOutline() {
        var query = Map.of("nodeId", 182L, "outlineId", 18L);
        var sql = statement("KbQuestionMapper.selectOutlineSubtree").getBoundSql(query);
        assertTrue(sql.getSql().contains("WHERE id=?"));
        assertTrue(sql.getSql().contains("AND outline_id=?"));
        assertTrue(sql.getSql().contains("child.outline_id=parent.outline_id AND child.parent_id=parent.id"));
        assertTrue(sql.getSql().contains("UNION DISTINCT"));
        assertEquals(2, sql.getParameterMappings().size());
    }

    @Test
    void relationQueriesAreBoundedToPageIdsAndHaveStableOrder() {
        Map<String, Object> input = Map.of("ids", List.of(9L, 3L));
        String points = statement("KbQuestionMapper.selectKpsForQuestions").getBoundSql(input).getSql().replaceAll("\\s+", " ");
        assertTrue(points.contains("WHERE question_id IN"));
        assertTrue(points.contains("ORDER BY question_id,kp_id"));
        assertEquals(2, statement("KbQuestionMapper.selectKpsForQuestions").getBoundSql(input).getParameterMappings().size());
        String bindings = statement("KbKpMapper.selectOutlineRowsForKps").getBoundSql(input).getSql().replaceAll("\\s+", " ");
        assertTrue(bindings.contains("WHERE b.kp_id IN"));
        assertTrue(bindings.contains("ORDER BY b.kp_id,b.outline_id,n.sort_order,n.id"));
    }

    @Test
    void nameLookupOnlyReadsIdAndNameForExplicitBoundIds() {
        var mapped = statement("KbKpMapper.selectNames");
        var bound = mapped.getBoundSql(Map.of("ids", List.of(9L, 3L)));
        assertEquals("SELECT id,name FROM kb_kp WHERE id IN ( ? , ? )",
                bound.getSql().replaceAll("\\s+", " ").trim());
        assertEquals(2, bound.getParameterMappings().size());
        assertEquals(com.ruoyi.knowledge.dto.KbKpName.class, mapped.getResultMaps().get(0).getType());
    }

    @Test
    void nestedMappingDoesNotCollapseTwoChaptersOfTheSameTextbook() throws Exception {
        // Run the actual MyBatis nested result mapper, not a hand-built DTO substitute.
        // The chapter id must participate in the outer row identity or MyBatis collapses it.
        RowSetMetaDataImpl metadata = new RowSetMetaDataImpl();
        String[] columns = {"kp_id", "outline_id", "node_id", "binding_outline_id", "outline_title",
                "subject", "textbook_version", "grade", "term", "edition", "node_title"};
        metadata.setColumnCount(columns.length);
        for (int i = 0; i < columns.length; i++) {
            metadata.setColumnName(i + 1, columns[i]); metadata.setColumnLabel(i + 1, columns[i]);
            metadata.setColumnType(i + 1, i < 4 ? Types.BIGINT : Types.VARCHAR);
            metadata.setNullable(i + 1, ResultSetMetaData.columnNullable);
        }
        CachedRowSet rows = RowSetProvider.newFactory().createCachedRowSet(); rows.setMetaData(metadata);
        for (long node : List.of(32L, 31L)) {
            rows.moveToInsertRow();
            for (int column = 1; column <= columns.length; column++) rows.updateNull(column);
            rows.updateLong(1, 4L); rows.updateLong(2, 16L); rows.updateLong(3, node); rows.updateLong(4, 16L);
            rows.updateString(5, "Textbook"); rows.updateString(6, "MATH");
            rows.updateString(11, "Chapter " + node); rows.insertRow(); rows.moveToCurrentRow();
        }
        rows.beforeFirst();
        // CachedRowSet implements JDBC data reads but does not implement isClosed().
        ResultSet resultSet = mock(ResultSet.class, org.mockito.AdditionalAnswers.delegatesTo(rows));
        doReturn(false).when(resultSet).isClosed();
        Statement jdbc = mock(Statement.class);
        when(jdbc.getResultSet()).thenReturn(resultSet); when(jdbc.getUpdateCount()).thenReturn(-1);
        MappedStatement mapped = statement("KbKpMapper.selectOutlineRowsForKps");
        var handler = new DefaultResultSetHandler(mock(Executor.class), mapped, null, null,
                mapped.getBoundSql(Map.of("ids", List.of(4L))), RowBounds.DEFAULT);
        List<Object> actual = handler.handleResultSets(jdbc);
        assertEquals(2, actual.size());
        List<KbKpOutlineRow> bindings = actual.stream().map(KbKpOutlineRow.class::cast).toList();
        assertEquals(List.of(31L, 32L), bindings.stream().map(row -> row.getBinding().getNodeId()).sorted().toList());
        assertTrue(bindings.stream().allMatch(row -> row.getKpId().equals(4L) && row.getOutlineId().equals(16L)));
    }

    private MappedStatement statement(String name) {
        return configuration.getMappedStatement("com.ruoyi.knowledge.mapper." + name);
    }
}
