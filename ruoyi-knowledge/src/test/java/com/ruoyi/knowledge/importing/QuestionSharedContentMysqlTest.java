package com.ruoyi.knowledge.importing;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.alibaba.fastjson2.JSON;
import com.github.pagehelper.Page;
import com.github.pagehelper.PageHelper;
import com.github.pagehelper.PageInterceptor;
import com.ruoyi.common.core.domain.model.LoginUser;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.domain.KbQuestion;
import com.ruoyi.knowledge.domain.KbOutlineNode;
import com.ruoyi.knowledge.dto.KbQuestionQuery;
import com.ruoyi.knowledge.html.KbHtmlCodec;
import com.ruoyi.knowledge.importing.domain.KbImportBatch;
import com.ruoyi.knowledge.importing.mapper.KbImportMapper;
import com.ruoyi.knowledge.importing.mapper.QuestionSharedContentMapper;
import com.ruoyi.knowledge.importing.mapper.QuestionV2Mapper;
import com.ruoyi.knowledge.mapper.KbAutomaticReviewMapper;
import com.ruoyi.knowledge.mapper.KbKpMapper;
import com.ruoyi.knowledge.mapper.KbOccurrenceMapper;
import com.ruoyi.knowledge.mapper.KbQuestionMapper;
import com.ruoyi.knowledge.mapper.KbOutlineMapper;
import com.ruoyi.knowledge.mapper.KbOutlineNodeMapper;
import com.ruoyi.knowledge.mapper.KbReviewMapper;
import com.ruoyi.knowledge.review.KbQualityWrite;
import com.ruoyi.knowledge.review.KbQualityWriteAspect;
import com.ruoyi.knowledge.review.KbAutomaticReviewQualification;
import com.ruoyi.knowledge.review.KbCandidateProxy;
import com.ruoyi.knowledge.review.KbReviewGate;
import com.ruoyi.knowledge.review.KbReviewLedger;
import com.ruoyi.knowledge.review.KbQuestionFingerprint;
import com.ruoyi.knowledge.review.ReviewModels.Fact;
import com.ruoyi.knowledge.service.impl.KbOutlineServiceImpl;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.Signature;
import com.ruoyi.knowledge.review.KbReviewService;
import com.ruoyi.knowledge.review.KbReviewProofs;
import com.ruoyi.knowledge.review.ReviewModels;
import com.ruoyi.knowledge.service.IKbKpService;
import com.ruoyi.knowledge.service.IKbSourceService;
import com.ruoyi.knowledge.service.impl.KbQuestionServiceImpl;
import com.ruoyi.knowledge.service.impl.KnowledgeDictionary;
import com.ruoyi.knowledge.storage.IKbAssetService;
import com.ruoyi.knowledge.storage.KbAssetServiceImpl;
import com.ruoyi.knowledge.storage.KbStorageProperties;
import com.ruoyi.knowledge.storage.LocalObjectStorage;
import com.ruoyi.knowledge.storage.domain.KbAsset;
import com.ruoyi.knowledge.storage.mapper.KbAssetMapper;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.stream.LongStream;
import org.apache.ibatis.scripting.defaults.DefaultParameterHandler;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.support.EncodedResource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.node.ObjectNode;

/** Uses an empty, dedicated schema on the local PRD-109-02 MySQL instance. */
@EnabledIfEnvironmentVariable(named = "KB_SHARED_TEST_JDBC_URL", matches = ".+")
class QuestionSharedContentMysqlTest {
    private static final String MIGRATION = "knowledge-question-shared-content-20261213.sql";
    private static final String ACTOR = "qcompat-fixture";
    private JdbcTemplate jdbc;
    private Configuration mapperConfiguration;
    private TransactionTemplate tx;
    private SqlSessionTemplate session;
    private KbQuestionMapper questions;
    private com.ruoyi.knowledge.mapper.PersonalQuestionMapper personal;
    private KbKpMapper points;
    private QuestionV2Mapper revisions;
    private QuestionSharedContentMapper content;
    private QuestionV2Writer writer;
    private KbQuestionServiceImpl service;
    private KbImportBatch batch;
    @TempDir Path lifecycleDirectory;

    @Test
    void installsWithoutBackfillAndKeepsSameQuestionVersionsAcrossWritesAndQueries() throws Exception {
        installFixture();
        var before = jdbc.queryForList("SELECT id,row_version,status,stem_html,v2_record_json FROM kb_question ORDER BY id");
        var beforeLinks = jdbc.queryForList("SELECT * FROM kb_question_kp ORDER BY question_id,kp_id");
        script(MIGRATION);
        script(MIGRATION);
        assertEquals(before, jdbc.queryForList("SELECT id,row_version,status,stem_html,v2_record_json FROM kb_question ORDER BY id"));
        assertEquals(beforeLinks, jdbc.queryForList("SELECT * FROM kb_question_kp ORDER BY question_id,kp_id"));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM kb_question_content", Integer.class));
        prepareWriter();

        var original = json("""
            {"intent":"create","clientKey":"group-a","creationKind":"AUTHORED","authorshipNote":"课堂样本",
             "stem":"校园义卖","stemHtml":"<p>校园义卖</p>","answerHtml":"<p>解答参考<img src='answer-diagram'></p>",
             "metadata":{"subject":"MATH","questionType":"SOLVING","contentKind":"EXERCISE","unitKind":"GROUP",
               "kpIds":["11","12"],"primaryKpId":"11","contextType":"SCHOOL","difficultyLevel":3,
               "difficultySource":"AUTHOR_ESTIMATE","difficultyCoefficient":0.81234567890123456789,"goalTypes":["QUANTITY","数量关系"],
               "chapterRefs":[{"nodeId":"21","role":"PRIMARY"},{"nodeId":"22","role":"SECONDARY"}],
               "methods":[{"name":"方程","methodCode":"EQUATION","role":"MAIN"},
                          {"name":"算术","methodCode":"ARITHMETIC","role":"AUX"}]},
             "items":[{"key":"P1","questionType":"CHOICE","stem":"选出数量","stemHtml":"<p>选出数量</p>",
                       "options":[{"key":"A","text":"4"},{"key":"B","html":"<p>5</p>"}],"answerHtml":"<p>A</p>"},
                      {"key":"P2","questionType":"FILL","stem":"写出数量","stemHtml":"<p>写出数量</p>"}]}
            """);
        long id = write(0, original).getQuestionId();
        assertEquals(id, write(0, original).getQuestionId());
        assertEquals("REUSED", write(1, original).getStatus());

        KbQuestion created = service.get(id);
        created.includeReadRecord();
        var head = content.publicHead(id);
        assertEquals(head.revisionId(), created.getContentRevisionId());
        assertEquals(3, head.difficultyLevel());
        assertEquals("AUTHOR_ESTIMATE", head.difficultySource());
        assertEquals("SCHOOL", head.contextType());
        assertEquals(List.of("PRIMARY", "SECONDARY"), content.kps(head.id()).stream().map(QuestionSharedContentMapper.Kp::role).toList());
        assertEquals(List.of(11L, 12L), content.kps(head.id()).stream().map(QuestionSharedContentMapper.Kp::kpId).toList());
        assertEquals(List.of(new QuestionSharedContentMapper.Chapter(21, 0, "PRIMARY"),
                new QuestionSharedContentMapper.Chapter(22, 1, "SECONDARY")), content.chapters(head.id()));
        checkChapterProjection(created, List.of(new KbQuestion.ChapterName("21", "单价和总价", "20"),
                new KbQuestion.ChapterName("22", "整数减法", "20")));
        assertEquals(List.of("QUANTITY", "数量关系"), content.goals(head.id()).stream().map(QuestionSharedContentMapper.Goal::value).toList());
        assertEquals(List.of("P1", "P2"), content.parts(head.id()).stream().map(QuestionSharedContentMapper.Part::key).toList());
        assertEquals(List.of("P1", "P1"), content.options(head.id()).stream().map(QuestionSharedContentMapper.Option::part).toList());
        assertEquals(List.of(31L), content.assets(head.id()));
        assertEquals("EQUATION", created.getQuestionV2().getJSONObject("metadata").getJSONArray("methods").getJSONObject(0).getString("methodCode"));
        assertTrue(created.getAnswerHtml().contains("kb-asset:31"));
        assertEquals("校园义卖", created.getQuestionV2().getString("stem"));
        assertTrue(created.getStemHtml().contains("校园义卖"));
        var originalCoefficient = new BigDecimal("0.81234567890123456789");
        assertEquals(originalCoefficient, json(content.revision(head.id(), head.revisionId()))
                .path("metadata").path("difficultyCoefficient").decimalValue());
        assertEquals(originalCoefficient, created.getQuestionV2().getJSONObject("metadata").getBigDecimal("difficultyCoefficient"));

        var sibling = original.deepCopy().put("clientKey", "group-b");
        var siblingMetadata = (ObjectNode) sibling.path("metadata");
        ((ObjectNode) siblingMetadata.path("methods").get(0)).put("role", "AUX");
        ((ObjectNode) siblingMetadata.path("methods").get(1)).put("role", "MAIN");
        long otherId = write(2, sibling).getQuestionId();
        var search = query();
        assertEquals(List.of(id), pagedIds(search));
        search.setMethodRole("AUX");
        assertEquals(List.of(otherId), pagedIds(search));
        search.setOutlineNodeId(23L);
        assertTrue(pagedIds(search).isEmpty());

        var renamed = patch(id, created.getRowVersion(), """
            {"metadata":{"methods":[{"name":"算术","role":"MAIN"},{"name":"改名后方程","role":"AUX"}]}}
            """);
        assertEquals(409, assertThrows(ServiceException.class, () -> write(3, renamed)).getCode());
        var incomplete = patch(id, created.getRowVersion(), """
            {"metadata":{"difficultyLevel":4}}
            """);
        assertEquals(400, assertThrows(ServiceException.class, () -> write(3, incomplete)).getCode());
        var changed = patch(id, created.getRowVersion(), """
            {"clearFields":["answerHtml"],"metadata":{"methods":[{"name":"算术","role":"MAIN"},{"name":"方程","role":"AUX"}]}}
            """);
        write(3, changed);
        KbQuestion revised = service.get(id);
        assertEquals(created.getRowVersion() + 1, revised.getRowVersion());
        assertNotEquals(created.getContentRevisionId(), revised.getContentRevisionId());
        assertEquals(List.of("ARITHMETIC", "EQUATION"), content.methods(head.id()).stream().map(QuestionSharedContentMapper.Method::code).toList());
        assertEquals(List.of("MAIN", "AUX"), content.methods(head.id()).stream().map(QuestionSharedContentMapper.Method::role).toList());
        assertTrue(content.assets(head.id()).isEmpty());
        var retained = json(content.revision(head.id(), head.revisionId()));
        assertTrue(retained.path("answerHtml").asString().contains("kb-asset:31"));
        assertNull(content.revision(content.publicHead(otherId).id(), head.revisionId()));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM kb_question_content_revision_asset WHERE revision_id=? AND asset_id=31",
                Integer.class, head.revisionId()));
        assertEquals(409, assertThrows(ServiceException.class, () -> write(4, changed)).getCode());
        write(4, patch(id, revised.getRowVersion(), "{\"metadata\":{\"title\":\"只改标题\"}}"));
        assertEquals("EQUATION", content.methods(head.id()).get(1).code());
        write(5, patch(id, service.get(id).getRowVersion(), "{\"metadata\":{\"methods\":null}}"));
        assertTrue(content.methods(head.id()).isEmpty());
        assertEquals(2, content.parts(head.id()).size());

        failLateAndCheckRollback(original, id);
        var difficultyPatch = new KbQuestion();
        difficultyPatch.setId(id);
        difficultyPatch.setRowVersion(service.get(id).getRowVersion());
        difficultyPatch.setDifficultyCoefficient(new BigDecimal("0.71"));
        difficultyPatch.setUpdateBy(ACTOR);
        KbQuestion adjusted = tx.execute(status -> service.updateDifficultyMetadata(difficultyPatch, false));
        assertEquals(new BigDecimal("0.71"), json(content.revision(head.id(), adjusted.getContentRevisionId()))
                .path("metadata").path("difficultyCoefficient").decimalValue());
        assertEquals(3, adjusted.getDifficultyLevel());
        assertLegacyReads();
        assertAutomaticChapters(otherId);
        long draftId = write(76, original.deepCopy().put("clientKey", "relationship-test")).getQuestionId();
        try {
            loginOwner(1L);
            assertRelationshipRevisions(draftId);
        } finally {
            SecurityContextHolder.clearContext();
        }
        assertPersonalRelationshipIsolation(draftId);
        assertKpDiagnosticsAndConcurrentCreate();
        assertChapterBindingApprovalIsolation();
        assertLegacyApprovalStampCompatibility();
        assertOfficialRevisionReviewLifecycle();
    }

    private void assertOfficialRevisionReviewLifecycle() throws Exception {
        jdbc.update("INSERT INTO kb_kp(id,name,subject) VALUES(51200,'修订自动审校夹具考点','MATH')");
        jdbc.update("INSERT INTO kb_kp_outline(kp_id,outline_id) VALUES(51200,20)");
        jdbc.update("INSERT INTO kb_outline_node_kp(node_id,kp_id) VALUES(21,51200)");

        var transactions = new DataSourceTransactionManager(jdbc.getDataSource());
        var properties = new KbStorageProperties();
        properties.setBucket("lifecycle-fixture");
        var objects = new LocalObjectStorage(lifecycleDirectory.toRealPath().resolve("objects").toString(), properties);
        var assets = new KbAssetServiceImpl(session.getMapper(KbAssetMapper.class), objects, properties, transactions);
        var codec = new KbHtmlCodec();
        var reviewMapper = session.getMapper(KbReviewMapper.class);
        var autoMapper = session.getMapper(KbAutomaticReviewMapper.class);
        var importMapper = session.getMapper(KbImportMapper.class);
        var gate = new KbReviewGate();
        var shared = new QuestionSharedContentService(content);
        var validator = new QuestionV2Validator();
        var sources = mock(IKbSourceService.class);
        var dictionary = mock(KnowledgeDictionary.class);
        var ledgerDir = Files.createDirectory(lifecycleDirectory.resolve("ledger"));
        var lease = new KbImportLeaseManager(importMapper);
        try (var ledger = new KbReviewLedger(ledgerDir.toString())) {
            var proofs = new KbReviewProofs(ledger, gate, reviewMapper, questions,
                    mock(KbCandidateProxy.class), new KbRecordHtmlConverter(), codec);
            var reviews = new KbReviewService(ledger, gate, questions, reviewMapper, dictionary, proofs, transactions, true);
            var revisionProof = new QuestionIntakeRevisionProof(autoMapper, assets, validator, codec);
            var qualification = new KbAutomaticReviewQualification(autoMapper, shared,
                    jdbc.queryForObject("SELECT DATE_FORMAT(CURRENT_DATE(),'%Y-%m-%d')", String.class), revisionProof);
            var inject = KbReviewService.class.getDeclaredMethod(
                    "setAutomaticReviewQualification", KbAutomaticReviewQualification.class);
            inject.setAccessible(true);
            inject.invoke(reviews, qualification);
            var lifecycleQuestions = new KbQuestionServiceImpl(questions, points, mock(IKbKpService.class),
                    assets, mock(KbOccurrenceMapper.class), dictionary, reviews, shared);
            var lifecycleWriter = transactionalFixture(new QuestionV2Writer(importMapper, revisions, lifecycleQuestions,
                    sources, assets, codec, shared), transactions, QuestionV2Writer.class);
            var lifecycleWorker = transactionalFixture(new KbImportItemWorker(lifecycleQuestions, sources, importMapper, codec),
                    transactions, KbImportItemWorker.class);
            var imports = new KbImportServiceImpl(importMapper, codec, null, lifecycleWorker, assets, sources, lease);
            var intake = new QuestionIntakeService(null, validator, null, imports, assets, importMapper, lease,
                    lifecycleWorker, lifecycleWriter, sources);
            assertRevisedQuestionReapproval(intake, reviews, reviewMapper, gate, ledger);
            assertRevisedBeforeFirstApproval(intake, reviews);
            assertRevisedDerivationKeepsFrozenParent(intake, reviews, reviewMapper, ledger);
            assertRevisedWithdrawalStaysBlocked(intake, reviews);
            assertForeignOrUnprovenRevisionStaysBlocked(intake, reviews, reviewMapper, lifecycleQuestions);
        } finally {
            lease.close();
            SecurityContextHolder.clearContext();
        }
    }

    private void assertRevisedQuestionReapproval(QuestionIntakeService intake, KbReviewService reviews,
            KbReviewMapper reviewMapper, KbReviewGate gate, KbReviewLedger ledger) {
        var key = "lifecycle:approved";
        var id = createLifecycleQuestion(intake, key, "已审校试题补充解法", true);
        manuallyApproveLifecycle(reviews, id);
        var original = autoItem(reviews, id, key);
        assertEquals(1, reviewMapper.draft(List.of(id), ACTOR));
        assertEquals(2L, questions.selectById(id).getRowVersion());
        assertEquals("SUCCESS", submitLifecycle(intake, "lifecycle:official-revision",
                lifecycleUpdate(id, key, 2, "<p>先列算式，再核对得数。</p>")).batch().getStatus());
        var revised = autoItem(reviews, id, key);
        assertEquals(3L, revised.rowVersion());
        assertNotEquals(original.contentRevisionId(), revised.contentRevisionId());
        assertEquals("VERSION_MISMATCH", autoReview(reviews, "lifecycle:stale", original, false).reasonCode());
        var preview = autoReview(reviews, "lifecycle:official-auto", revised, true);
        assertEquals("READY_TO_APPROVE", preview.status(), preview.toString());
        assertEquals("DRAFT", questions.selectById(id).getStatus());
        assertNull(ledger.prepared(preview.operationId()));
        var committed = autoReview(reviews, "lifecycle:official-auto", revised, false);
        assertEquals("APPROVED", committed.status(), committed.toString());
        assertEquals("4", committed.rowVersion());
        assertEquals("ALREADY_APPROVED", autoReview(reviews, "lifecycle:official-auto", revised, false).status());
        assertEquals(List.of(id), reviewMapper.teacherUsableIds(List.of(id), reviews.approvalJson(), false));
        gate.enter();
        try {
            assertEquals(committed.operationId(),
                    reviews.freezeParent(id, 4L, null, committed.contentHash()).approvalOperationId());
        } finally {
            gate.leave();
        }
        var secondAnalysis = "<p>以另一种方式再次解释。</p>";
        var rejected = submitLifecycle(intake, "lifecycle:ready-update-rejected",
                lifecycleUpdate(id, key, 4, secondAnalysis)).batch();
        assertEquals("FAILED", rejected.getStatus());
        assertTrue(rejected.getItems().get(0).getMessage().contains("正式题请使用同版审校修订"));
        assertEquals("READY", questions.selectById(id).getStatus());
        assertEquals(4L, questions.selectById(id).getRowVersion());
        assertEquals(1, reviewMapper.draft(List.of(id), ACTOR));
        assertEquals(5L, questions.selectById(id).getRowVersion());
        assertEquals("SUCCESS", submitLifecycle(intake, "lifecycle:second-official-revision",
                lifecycleUpdate(id, key, 5, secondAnalysis)).batch().getStatus());
        var newRevision = autoItem(reviews, id, key);
        assertEquals(6L, newRevision.rowVersion());
        var reusedEvidence = autoReview(reviews, "lifecycle:reused-evidence", newRevision, false);
        assertEquals("STALE_EVIDENCE", reusedEvidence.reasonCode(), reusedEvidence.toString());
        var fresh = new ReviewModels.AutoBatchItem(id, key, newRevision.rowVersion(), newRevision.contentRevisionId(),
                newRevision.contentHash(), "d".repeat(64), "e".repeat(64));
        var secondCommit = autoReview(reviews, "lifecycle:second-official-auto", fresh, false);
        assertEquals("APPROVED", secondCommit.status(), secondCommit.toString());
        assertEquals("7", secondCommit.rowVersion());
    }

    private void assertRevisedBeforeFirstApproval(QuestionIntakeService intake, KbReviewService reviews) {
        var key = "lifecycle:new-entry";
        var id = createLifecycleQuestion(intake, key, "第一次审校前补解析");
        var update = lifecycleUpdate(id, key, 0, "<p>第二种算法同样得到 14。</p>");
        assertEquals("SUCCESS", submitLifecycle(intake, "lifecycle:first-update", update).batch().getStatus());
        var revised = autoItem(reviews, id, key);
        assertEquals(1L, revised.rowVersion());
        assertEquals("SUCCESS", submitLifecycle(intake, "lifecycle:additional-receipt",
                update.deepCopy().put("rowVersion", "1")).batch().getStatus());
        assertEquals(revised, autoItem(reviews, id, key), "no-op receipt cannot replace the actual revision");
        var result = autoReview(reviews, "lifecycle:first-auto", revised, false);
        assertEquals("APPROVED", result.status(), result.toString());
        assertEquals("2", result.rowVersion());
    }

    private void assertRevisedDerivationKeepsFrozenParent(QuestionIntakeService intake, KbReviewService reviews,
            KbReviewMapper reviewMapper, KbReviewLedger ledger) {
        var parentKey = "lifecycle:derived-parent";
        var parentId = createLifecycleQuestion(intake, parentKey, "变式使用已经转正的母题");
        var parent = autoReview(reviews, "lifecycle:parent-auto", autoItem(reviews, parentId, parentKey), false);
        assertEquals("APPROVED", parent.status(), parent.toString());
        var deriveKey = "lifecycle:derived-origin";
        var derived = json("""
            {"intent":"derive","creationKind":"DERIVED","stem":"应用同一算法的另一道题",
             "stemHtml":"<p>应用同一算法的另一道题</p>","answerHtml":"<p>18</p>",
             "derivation":{"operation":"CHANGE_VALUES","changeNote":"替换题面数据","preservedNote":"保留求解方法"},
             "metadata":{"subject":"MATH","questionType":"FILL","contentKind":"EXERCISE","kpIds":["51200"]}}
            """).put("clientKey", deriveKey).put("parentId", Long.toString(parentId))
                .put("expectedParentRowVersion", parent.rowVersion()).put("expectedParentContentHash", parent.contentHash());
        var created = submitLifecycle(intake, "lifecycle:derive", derived).batch();
        assertEquals("SUCCESS", created.getStatus(), created.getItems().get(0).getMessage());
        var childId = created.getItems().get(0).getQuestionId();
        var updateKey = "lifecycle:derived-update";
        var revised = submitLifecycle(intake, "lifecycle:derived-revision",
                lifecycleUpdate(childId, updateKey, 0, "<p>沿母题方法复核得到 18。</p>")).batch();
        assertEquals("SUCCESS", revised.getStatus(), revised.getItems().get(0).getMessage());

        var wrong = autoReview(reviews, "lifecycle:derived-wrong-origin", autoItem(reviews, childId, updateKey), true);
        assertEquals("AUTO_INTAKE_ORIGIN", wrong.reasonCode(), wrong.toString());
        var item = autoItem(reviews, childId, deriveKey);
        var preview = autoReview(reviews, "lifecycle:derived-auto", item, true);
        assertEquals("READY_TO_APPROVE", preview.status(), preview.toString());
        assertTrue(preview.checks().stream().anyMatch(check -> "ORIGIN".equals(check.code()) && check.passed()));
        var approved = autoReview(reviews, "lifecycle:derived-auto", item, false);
        assertEquals("APPROVED", approved.status(), approved.toString());
        assertEquals("2", approved.rowVersion());
        assertEquals(List.of(parentId, childId),
                reviewMapper.teacherUsableIds(List.of(parentId, childId), reviews.approvalJson(), false));
        assertTrue(ledger.prepared(approved.operationId()).evidence().stream()
                .anyMatch(value -> "BINDING".equals(value.kind())));
    }

    private void assertRevisedWithdrawalStaysBlocked(QuestionIntakeService intake, KbReviewService reviews) {
        var key = "lifecycle:explicit-withdrawal";
        var id = createLifecycleQuestion(intake, key, "明确治理后仍需保持禁用");
        manuallyApproveLifecycle(reviews, id);
        reviews.act(id, "RETURN_TO_DRAFT",
                new ReviewModels.Command("lifecycle:confirmed-withdrawal", 1L, "明确停用", false, "STOP_USE"));
        assertEquals("SUCCESS", submitLifecycle(intake, "lifecycle:withdrawal-update",
                lifecycleUpdate(id, key, 2, "<p>最新版解法不覆盖已确认停用。</p>")).batch().getStatus());
        var result = autoReview(reviews, "lifecycle:withdrawal-auto", autoItem(reviews, id, key), false);
        assertEquals("LIFECYCLE_BLOCKED", result.reasonCode(), result.toString());
        assertFalse(reviews.readiness(id).eligible());
    }

    private void assertForeignOrUnprovenRevisionStaysBlocked(QuestionIntakeService intake, KbReviewService reviews,
            KbReviewMapper reviewMapper, KbQuestionServiceImpl lifecycleQuestions) {
        var key = "lifecycle:foreign-revision";
        var id = createLifecycleQuestion(intake, key, "原录本人但修订来自其他工位");
        manuallyApproveLifecycle(reviews, id);
        assertEquals(1, reviewMapper.draft(List.of(id), ACTOR));
        loginLifecycle(233L, "third-party-fixture");
        assertEquals("SUCCESS", submitLifecycle(intake, "lifecycle:other-actor",
                lifecycleUpdate(id, key, 2, "<p>另一工位的实质修改。</p>")).batch().getStatus());
        loginLifecycle(132L, ACTOR);
        var foreign = autoReview(reviews, "lifecycle:foreign-auto", autoItem(reviews, id, key), false);
        assertEquals("BLOCKED", foreign.status(), foreign.toString());
        assertFalse(reviews.readiness(id).eligible());

        var noOpKey = "lifecycle:no-op-unproven";
        var noOpId = createLifecycleQuestion(intake, noOpKey, "非录题器修订不得借其他回执");
        manuallyApproveLifecycle(reviews, noOpId);
        assertEquals(1, reviewMapper.draft(List.of(noOpId), ACTOR));
        assertEquals("FAILED", submitLifecycle(intake, "lifecycle:failed-revision",
                lifecycleUpdate(noOpId, noOpKey, 1, "<p>用过期版本的失败修订。</p>")).batch().getStatus());
        var metadataEdit = new KbQuestion();
        metadataEdit.setId(noOpId);
        metadataEdit.setRowVersion(2L);
        metadataEdit.setDifficultyCoefficient(new BigDecimal("0.73"));
        metadataEdit.setUpdateBy(ACTOR);
        tx.execute(status -> lifecycleQuestions.updateDifficultyMetadata(metadataEdit, false));
        var current = autoItem(reviews, noOpId, noOpKey);
        assertEquals(3L, current.rowVersion());
        assertEquals("SUCCESS", submitLifecycle(intake, "lifecycle:no-op-receipt",
                lifecycleUpdate(noOpId, noOpKey, 3, "<p>原来的解法。</p>")).batch().getStatus());
        assertEquals(current, autoItem(reviews, noOpId, noOpKey));
        var unproven = autoReview(reviews, "lifecycle:unproven-auto", current, false);
        assertEquals("BLOCKED", unproven.status(), unproven.toString());
        assertFalse(reviews.readiness(noOpId).eligible());
    }

    private long createLifecycleQuestion(QuestionIntakeService intake, String key, String stem) {
        return createLifecycleQuestion(intake, key, stem, false);
    }

    private long createLifecycleQuestion(QuestionIntakeService intake, String key, String stem, boolean extracted) {
        loginLifecycle(132L, ACTOR);
        var record = json("""
            {"intent":"create","creationKind":"AUTHORED","authorshipNote":"离线教学样例",
             "answerHtml":"<p>14</p>","analysisHtml":"<p>原来的解法。</p>",
             "metadata":{"subject":"MATH","questionType":"FILL","contentKind":"EXERCISE","kpIds":["51200"]}}
            """).put("clientKey", key).put("stem", stem).put("stemHtml", "<p>" + stem + "</p>");
        if (extracted) {
            record.put("creationKind", "EXTRACTED");
            record.remove("authorshipNote");
        }
        var result = submitLifecycle(intake, key + ":create", record).batch();
        assertEquals("SUCCESS", result.getStatus(), result.getItems().get(0).getMessage());
        return result.getItems().get(0).getQuestionId();
    }

    private QuestionIntakeService.Receipt submitLifecycle(QuestionIntakeService intake, String batchKey, ObjectNode record) {
        var request = json("""
            {"schemaVersion":"question-intake/v2","request":{"schemaVersion":"kb-question-records/v2"},"intake":[]}
            """);
        var body = (ObjectNode) request.path("request");
        body.put("idempotencyKey", batchKey);
        body.put("origin", session.getMapper(KbImportMapper.class).selectInstanceId());
        body.putArray("records").add(record);
        var evidence = request.putArray("intake").addObject().put("clientKey", record.path("clientKey").asString());
        if ("EXTRACTED".equals(record.path("creationKind").asString())) {
            evidence.put("sourceHasFigure", false)
                    .putObject("sourceRef").put("input", "local-fixture.pdf").put("locator", "第 1 页第 1 题");
        }
        return intake.submit(QuestionV2Validator.JSON.writeValueAsBytes(request), null);
    }

    private static ObjectNode lifecycleUpdate(long id, String key, long rowVersion, String analysisHtml) {
        return json("{}").put("intent", "update").put("clientKey", key).put("questionId", Long.toString(id))
                .put("rowVersion", Long.toString(rowVersion)).put("analysisHtml", analysisHtml);
    }

    private void manuallyApproveLifecycle(KbReviewService reviews, long id) {
        loginLifecycle(231L, "fixture-reviewer");
        reviews.act(id, "APPROVE",
                new ReviewModels.Command("lifecycle:human:" + id, 0L, "基准审校", true, null,
                        reviews.readiness(id).contentHash()));
        loginLifecycle(132L, ACTOR);
    }

    private ReviewModels.AutoBatchItem autoItem(KbReviewService reviews, long id, String key) {
        var value = questions.selectById(id);
        return new ReviewModels.AutoBatchItem(id, key, value.getRowVersion(), value.getContentRevisionId(),
                reviews.readiness(id).contentHash(), "b".repeat(64), "c".repeat(64));
    }

    private static ReviewModels.AutoItemResult autoReview(KbReviewService reviews, String key,
            ReviewModels.AutoBatchItem item, boolean dryRun) {
        return reviews.autoApproveBatch(new ReviewModels.AutoBatchCommand(dryRun, key, "a".repeat(64),
                List.of(item))).items().get(0);
    }

    private static void loginLifecycle(long id, String name) {
        var user = new com.ruoyi.common.core.domain.entity.SysUser(id);
        user.setUserName(name);
        var login = new LoginUser(id, null, user, Set.of("knowledge:question:approve", "knowledge:question:edit"));
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(login, null, List.of()));
    }

    private static <T> T transactionalFixture(T target, DataSourceTransactionManager manager, Class<T> type) {
        var factory = new ProxyFactory(target);
        factory.setProxyTargetClass(true);
        factory.addAdvice(new TransactionInterceptor(manager, new AnnotationTransactionAttributeSource()));
        return type.cast(factory.getProxy());
    }

    private void assertRelationshipRevisions(long id) {
        var previous = service.get(id);
        Long revision = previous.getContentRevisionId();
        var frozenMethods = content.methods(content.publicHead(id).id());
        var priorRecord = json(previous.getV2RecordJson());
        var relation = relationshipPatch(id, previous.getRowVersion(), revision,
                """
                {"kpIds":["12"],"primaryKpId":"12","chapterRefs":[{"nodeId":"22","role":"PRIMARY"}]}
                """);
        write(77, relation);
        var saved = service.get(id);
        assertEquals(previous.getRowVersion() + 1, saved.getRowVersion());
        assertNotEquals(revision, saved.getContentRevisionId());
        assertEquals(List.of(12L), saved.getKpIds());
        assertEquals("DRAFT", saved.getStatus());
        assertFalse(saved.relationshipReview().needsReview());
        var head = content.publicHead(id);
        assertEquals(frozenMethods, content.methods(head.id()));
        var afterRecord = json(saved.getV2RecordJson());
        assertEquals(priorRecord.path("stemHtml"), afterRecord.path("stemHtml"));
        assertEquals(priorRecord.path("sourceFingerprint"), afterRecord.path("sourceFingerprint"));
        assertEquals(priorRecord.path("metadata").path("difficultyCoefficient"),
                afterRecord.path("metadata").path("difficultyCoefficient"));

        assertEquals(id, write(77, relation).getQuestionId());
        assertEquals(409, assertThrows(ServiceException.class, () -> write(78, relation)).getCode());
        var current = relation.deepCopy().put("rowVersion", saved.getRowVersion().toString())
                .put("expectedContentRevisionId", saved.getContentRevisionId().toString());
        write(78, current);
        assertEquals(saved.getContentRevisionId(), service.get(id).getContentRevisionId());
        assertEquals(409, assertThrows(ServiceException.class, () -> write(79,
                current.deepCopy().put("expectedContentRevisionId", revision.toString()))).getCode());
        var crossSubject = current.deepCopy();
        ((ObjectNode) crossSubject.path("metadata").path("chapterRefs").get(0)).put("nodeId", "27");
        assertEquals(400, assertThrows(ServiceException.class, () -> write(79, crossSubject)).getCode());
        var reviewed = service.get(902L);
        assertEquals(409, assertThrows(ServiceException.class, () -> write(79,
                relationshipPatch(902L, reviewed.getRowVersion(), 1L, current.path("metadata").toString()))).getCode());
        var versionless = service.get(913L);
        assertEquals(409, assertThrows(ServiceException.class, () -> write(79,
                relationshipPatch(913L, versionless.getRowVersion(), 1L, current.path("metadata").toString()))).getCode());

        write(79, patch(id, saved.getRowVersion(), "{\"metadata\":{\"kpIds\":[\"11\"]}}"));
        var merged = service.get(id);
        assertEquals(List.of(11L,12L), merged.getKpIds());
        assertEquals("12", json(merged.getV2RecordJson()).path("metadata").path("primaryKpId").asString());
        var clear = relationshipPatch(id, merged.getRowVersion(), merged.getContentRevisionId(),
                "{\"kpIds\":[],\"primaryKpId\":null,\"chapterRefs\":[]}");
        var evidence = json("{\"clientKey\":\"revise-links\",\"missingKnowledgePointReason\":\"待核教材依据\"}");
        tx.execute(status -> writer.write(batch, 80, clear, evidence, Map.of()));
        var cleared = service.get(id);
        assertEquals(List.of(), cleared.getKpIds());
        assertEquals("待核教材依据", cleared.relationshipReview().missingKnowledgePointReason());
        assertTrue(cleared.relationshipReview().missingKp());
        assertTrue(content.chapters(head.id()).isEmpty());
        var finder = new KbQuestionQuery();
        finder.setIds(List.of(id, 902L));
        finder.setPurpose("MAINTENANCE");
        finder.setRelationshipIssue("MISSING_KP");
        assertEquals(List.of(id), service.list(finder).stream().map(KbQuestion::getId).toList());
        finder.setRelationshipIssue("MISSING_CONTENT_REVISION");
        assertEquals(List.of(902L), service.list(finder).stream().map(KbQuestion::getId).toList());
    }

    private static ObjectNode relationshipPatch(long id, long row, long revision, String metadata) {
        return QuestionV2Validator.JSON.createObjectNode().put("intent", "reviseLinks").put("clientKey", "revise-links")
                .put("questionId", Long.toString(id)).put("rowVersion", Long.toString(row))
                .put("expectedContentRevisionId", Long.toString(revision)).set("metadata", json(metadata));
    }

    private void assertPersonalRelationshipIsolation(long sourceId) {
        var source = service.get(sourceId);
        var shared = new QuestionSharedContentService(content);
        var privateQuestions = new com.ruoyi.knowledge.personalquestion.PersonalQuestionService(
                personal, service, mock(KbReviewService.class), new KbHtmlCodec(), shared, revisions);
        jdbc.update("""
            INSERT INTO kb_personal_question_copy(id,owner_id,source_question_id,source_row_version,title,subject,
                question_type,stem_html,stem_text)
            VALUES(801,7,?,?,'Math practice','MATH','SOLVING','<p>Personal fixture</p>','Personal fixture')
            """, sourceId, source.getRowVersion());
        var snapshot = json(source.getV2RecordJson()).put("questionId", "801");
        long original = tx.execute(status -> shared.savePersonal(801L, 0L, snapshot, source.getStemHash(), List.of(), ACTOR));
        try {
            loginOwner(8L);
            var patch = new com.ruoyi.knowledge.personalquestion.PersonalQuestionModels.RelationshipEdit(
                    "0", Long.toString(original),
                    json("{\"kpIds\":[\"11\"],\"primaryKpId\":\"11\",\"chapterRefs\":[]}"), null);
            assertEquals(404, assertThrows(ServiceException.class, () -> privateQuestions.reviseRelationships(801, patch)).getCode());
            loginOwner(7L);
            assertEquals(1L, privateQuestions.list(1, 1, null, null, null, "MISSING_KP").total());
            var updated = tx.execute(status -> privateQuestions.reviseRelationships(801, patch));
            assertEquals("1", updated.rowVersion());
            assertNotEquals(Long.toString(original), updated.contentRevisionId());
            assertFalse(updated.relationshipReview().needsReview());
            assertEquals(0L, privateQuestions.list(1, 1, null, null, null, "MISSING_KP").total());
            assertEquals(source.getContentRevisionId(), service.get(sourceId).getContentRevisionId());
            assertEquals(409, assertThrows(ServiceException.class, () -> privateQuestions.reviseRelationships(801, patch)).getCode());
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private static void loginOwner(long id) {
        var user = new com.ruoyi.common.core.domain.entity.SysUser(id);
        user.setUserName(ACTOR);
        var login = new LoginUser(id, null, user, Set.of("knowledge:question:list", "knowledge:question:query"));
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(login, null, List.of()));
    }

    private void assertKpDiagnosticsAndConcurrentCreate() throws Exception {
        jdbc.update("INSERT INTO kb_kp(id,name,subject) VALUES (41,'候选缺章','MATH'),(42,'候选错册','MATH'),(43,'候选正常','MATH')");
        jdbc.update("INSERT INTO kb_kp_outline(kp_id,outline_id) VALUES (41,20),(42,26),(43,20)");
        jdbc.update("INSERT INTO kb_outline_node_kp(kp_id,node_id) VALUES (42,21),(43,22)");
        jdbc.update("INSERT INTO kb_kp_edge(from_kp_id,to_kp_id,kind) VALUES (43,41,'NEST')");
        var outlines = mock(com.ruoyi.knowledge.mapper.KbOutlineMapper.class);
        var book = new com.ruoyi.knowledge.domain.KbOutline();
        book.setSubject("MATH"); book.setCatalogKind("TEXTBOOK");
        when(outlines.lockById(20L)).thenReturn(book);
        var kpService = new com.ruoyi.knowledge.service.impl.KbKpServiceImpl(points, outlines, mock(KnowledgeDictionary.class));
        var query = new com.ruoyi.knowledge.domain.KbKp();
        query.setName("候选");
        query.setChapterIssue("MISSING");
        assertEquals(List.of(42L,41L), kpService.list(query).stream().map(point -> point.getId()).toList());
        query.setChapterIssue("CONFLICT");
        assertEquals(List.of(42L), kpService.list(query).stream().map(point -> point.getId()).toList());
        assertEquals(2, kpService.get(42L).getChapterReview().issues().size());
        assertEquals(43L, kpService.get(41L).getRootId());
        assertEquals(2, kpService.get(41L).getDepth());

        var barrier = new java.util.concurrent.CyclicBarrier(2);
        var count = new java.util.concurrent.atomic.AtomicInteger();
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        java.util.concurrent.Callable<Integer> create = () -> {
            var value = new com.ruoyi.knowledge.domain.KbKp();
            value.setName("并发查重样本" + count.incrementAndGet());
            value.setDescription("核对等量关系在不同名称下的同一数学概念");
            value.setSubject("MATH");
            value.setOutlineIds(List.of(20L));
            value.setCreateBy(ACTOR);
            barrier.await(10, java.util.concurrent.TimeUnit.SECONDS);
            try {
                tx.execute(status -> kpService.create(value));
                return 200;
            } catch (ServiceException conflict) {
                return conflict.getCode();
            }
        };
        try {
            var first = pool.submit(create);
            var second = pool.submit(create);
            assertEquals(Set.of(200, 409), Set.of(first.get(15, java.util.concurrent.TimeUnit.SECONDS),
                    second.get(15, java.util.concurrent.TimeUnit.SECONDS)));
            assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM kb_kp WHERE name LIKE '并发查重样本%'", Integer.class));
            var existing = jdbc.queryForObject("SELECT name FROM kb_kp WHERE name LIKE '并发查重样本%'", String.class);
            var duplicate = new com.ruoyi.knowledge.domain.KbKp();
            duplicate.setName(existing);
            duplicate.setSubject("MATH");
            duplicate.setOutlineIds(List.of(20L));
            assertEquals(409, assertThrows(ServiceException.class, () -> tx.execute(
                    status -> kpService.create(duplicate))).getCode());
        } finally {
            pool.shutdownNow();
        }
    }

    private void assertChapterBindingApprovalIsolation() throws Exception {
        jdbc.update("""
            INSERT INTO kb_outline(id,title,catalog_kind,subject,grade,status,row_version,review_stamp)
            VALUES (7001,'chapter-review','TEXTBOOK','MATH','G7','CONFIRMED',4,JSON_ARRAY(2,'DRAFT','MATH','TEXTBOOK')),
                   (7002,'separate-book','TEXTBOOK','MATH','G7','CONFIRMED',0,NULL)
            """);
        jdbc.update("""
            INSERT INTO kb_outline_node(id,outline_id,title,row_version)
            VALUES (7021,7001,'Measured chapter',5),(7022,7001,'Sibling chapter',3),(7023,7002,'Separate chapter',1)
            """);
        jdbc.update("""
            INSERT INTO kb_kp(id,name,subject)
            VALUES(7811,'Retained point','MATH'),(7812,'Other retained point','MATH'),(7813,'Cross-chapter point','MATH'),
                  (7814,'Unused appended point','MATH'),(7815,'Separate book point','MATH')
            """);
        jdbc.update("INSERT INTO kb_kp_outline(kp_id,outline_id) VALUES(7811,7001),(7812,7001),(7813,7001),(7815,7002)");
        jdbc.update("INSERT INTO kb_outline_node_kp(node_id,kp_id) VALUES(7021,7811),(7021,7812),(7022,7813),(7023,7815)");
        jdbc.update("""
            INSERT INTO kb_question(id,row_version,status,subject,title,stem_html,stem_hash)
            VALUES(10461,1,'READY','MATH','G06-retained','<p>Old item</p>',REPEAT('a',64)),
                  (10462,1,'READY','MATH','G06-added-own','<p>Other chapter</p>',REPEAT('b',64)),
                  (10463,1,'READY','MATH','G06-control','<p>Separate book</p>',REPEAT('c',64)),
                  (10464,1,'READY','MATH','G06-removal-neighbor','<p>Retained point</p>',REPEAT('d',64))
            """);
        jdbc.update("INSERT INTO kb_question_kp(question_id,kp_id) VALUES(10461,7811),(10462,7813),(10463,7815),(10464,7812)");
        var books = session.getMapper(KbOutlineMapper.class);
        var nodes = session.getMapper(KbOutlineNodeMapper.class);
        var review = session.getMapper(KbReviewMapper.class);
        var catalog = new KbOutlineServiceImpl(books, nodes, points, mock(KnowledgeDictionary.class));
        var quality = new KbQualityWriteAspect(new KbReviewGate(), mock(KbReviewService.class), review, books, nodes,
                tx.getTransactionManager());
        var chapterAnnotation = KbOutlineServiceImpl.class.getMethod("updateNode", KbOutlineNode.class)
                .getAnnotation(KbQualityWrite.class);
        var ids = List.of(10461L, 10462L, 10463L, 10464L);
        var original = review.facts(10461L);
        var approval = QuestionV2Validator.JSON.writeValueAsString(ids.stream()
                .map(id -> Map.of("questionId", id, "rowVersion", 1, "facts", review.facts(id))).toList());
        assertEquals(ids, review.usableIds(ids, approval));

        var appended = updateChapter(catalog, quality, chapterAnnotation, 5, "Measured chapter", List.of(7811L, 7812L, 7813L));
        assertEquals(List.of("10462"), appended.getAffectedQuestionIds());
        assertEquals(6L, appended.getRowVersion());
        assertEquals(original, review.facts(10461L));
        assertEquals(List.of(10461L, 10463L, 10464L), review.usableIds(ids, approval));
        assertEquals(1L, questions.selectById(10461L).getRowVersion());
        assertEquals("READY", questions.selectById(10461L).getStatus());
        assertEquals("DRAFT", questions.selectById(10462L).getStatus());
        assertEquals(List.of(7813L), nodes.selectKpIds(7022L));
        assertEquals(409, assertThrows(ServiceException.class, () ->
                updateChapter(catalog, quality, chapterAnnotation, 5, "Measured chapter", List.of(7811L, 7812L))).getCode());

        var second = updateChapter(catalog, quality, chapterAnnotation, 6, "Measured chapter",
                List.of(7811L, 7812L, 7813L, 7814L));
        assertEquals(List.of(), second.getAffectedQuestionIds());
        assertEquals(7L, second.getRowVersion());
        assertEquals(List.of(7001L), points.selectOutlineIds(7814L));
        assertEquals(original, review.facts(10461L));
        assertEquals(List.of(10461L, 10463L, 10464L), review.teacherUsableIds(ids, approval, false));
        assertEquals(List.of(10461L, 10463L, 10464L), review.teacherUsableIds(ids, approval, true));

        var removed = updateChapter(catalog, quality, chapterAnnotation, 7, "Measured chapter", List.of(7812L, 7813L, 7814L));
        assertEquals(List.of("10461"), removed.getAffectedQuestionIds());
        assertEquals(List.of(10463L, 10464L), review.usableIds(ids, approval));
        assertEquals("DRAFT", questions.selectById(10461L).getStatus());

        var renamed = updateChapter(catalog, quality, chapterAnnotation, 8, "Changed chapter", List.of(7812L, 7813L, 7814L));
        assertTrue(renamed.getAffectedQuestionIds().contains("10464"));
        assertEquals("DRAFT", books.selectById(7001L).getStatus());
        assertEquals("DRAFT", questions.selectById(10464L).getStatus());
        assertEquals(List.of(10463L), review.usableIds(ids, approval));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM kb_outline WHERE id=7001 AND review_stamp IS NOT NULL",
                Integer.class));
    }

    private static KbOutlineNode updateChapter(KbOutlineServiceImpl catalog, KbQualityWriteAspect quality,
            KbQualityWrite command, long version, String title, List<Long> points) throws Exception {
        var request = new KbOutlineNode();
        request.setId(7021L);
        request.setOutlineId(7001L);
        request.setRowVersion(version);
        request.setTitle(title);
        request.setSortOrder(0);
        request.setKpIds(points);
        var invocation = mock(ProceedingJoinPoint.class);
        var signature = mock(Signature.class);
        when(signature.getName()).thenReturn("updateNode");
        when(invocation.getSignature()).thenReturn(signature);
        when(invocation.getArgs()).thenReturn(new Object[]{request});
        try {
            when(invocation.proceed()).thenAnswer(call -> catalog.updateNode(request));
            return (KbOutlineNode) quality.write(invocation, command);
        } catch (Exception exception) {
            throw exception;
        } catch (Throwable exception) {
            throw new AssertionError(exception);
        }
    }

    private void assertLegacyApprovalStampCompatibility() throws Exception {
        // Each row is an already approved teaching question whose outline uses one legacy JSON representation.
        String[] stamps = {null, "null", "[3,\"CONFIRMED\",\"MATH\",\"TEXTBOOK\"]", "[8,null,\"浙教版\",\"🙂\"]",
                JSON.toJSONString("旧印记 甲 "), "42", "true", "[]", "{}",
                "{\"outline\":\"历史字段\",\"description\":\"旧式对象\",\"nodes\":{\"11109\":[1,2]}}",
                "{\"description\":\"历史节点\",\"nodes\":{\"11110\":[1,2]}}",
                "{\"outline\":null,\"nodes\":null}",
                "{\"outline\":[8,\"CONFIRMED\",\"MATH\",\"TEXTBOOK\"],\"nodes\":{\"11112\":[3,11012]}}",
                "{\"$kbOutlineReviewStampVersion\":\"1\",\"outline\":[1],\"nodes\":{}}", "\"42\""};
        List<Long> ids = new ArrayList<>();
        for (int index = 0; index < stamps.length; index++) {
            long outline = 11000L + index, node = 11100L + index, point = 11200L + index, question = 11300L + index;
            jdbc.update("""
                INSERT INTO kb_outline(id,title,catalog_kind,subject,grade,status,row_version,review_stamp)
                VALUES (?,'legacy-stamp-form','TEXTBOOK','MATH','G7','CONFIRMED',7,CAST(? AS JSON))
                """, outline, stamps[index]);
            jdbc.update("INSERT INTO kb_outline_node(id,outline_id,title,row_version) VALUES(?,?,'Legacy chapter',5)",
                    node, outline);
            jdbc.update("INSERT INTO kb_kp(id,name,subject) VALUES(?,'Legacy stamp point','MATH')", point);
            jdbc.update("INSERT INTO kb_kp_outline(kp_id,outline_id) VALUES(?,?)", point, outline);
            jdbc.update("INSERT INTO kb_outline_node_kp(node_id,kp_id) VALUES(?,?)", node, point);
            jdbc.update("""
                INSERT INTO kb_question(id,row_version,status,subject,title,stem_html,stem_hash)
                VALUES(?,1,'READY','MATH','Legacy approval','<p>Original</p>',REPEAT('a',64))
                """, question);
            jdbc.update("INSERT INTO kb_question_kp(question_id,kp_id) VALUES(?,?)", question, point);
            ids.add(question);
        }
        // One approved question can use points spread over several old stamp shapes.
        jdbc.update("""
            INSERT INTO kb_question(id,row_version,status,subject,title,stem_html,stem_hash)
            VALUES(11399,1,'READY','MATH','Legacy mixed approval','<p>Original mix</p>',REPEAT('b',64))
            """);
        jdbc.update("INSERT INTO kb_question_kp(question_id,kp_id) VALUES(11399,11200),(11399,11201),(11399,11202),(11399,11209),(11399,11212)");
        ids.add(11399L);
        attachRepeatedSourceAndParents(11399L);

        var current = session.getMapper(KbReviewMapper.class);
        var legacySession = readHistoricalReviewMapper();
        var legacy = legacySession == null ? null : legacySession.getMapper(KbReviewMapper.class);
        for (String collation : List.of("utf8mb4_0900_ai_ci", "utf8mb4_general_ci", "utf8mb4_bin")) {
            tx.executeWithoutResult(status -> {
                jdbc.execute("SET SESSION collation_connection=" + collation);
                assertApprovalDigestsMatch(ids, legacySession, legacy, current, collation);
            });
        }

        // First binding-only edit wraps the legacy object rather than consuming its user-defined keys.
        var outlines = session.getMapper(KbOutlineMapper.class);
        long question = 11312L;
        List<Fact> prior = current.facts(question);
        tx.executeWithoutResult(status -> {
            assertEquals(0, outlines.clearNodeReviewStamp(11012L, 11112L));
            assertEquals(1, outlines.preserveNodeReviewStamp(11012L, 11112L, 5L));
            jdbc.update("UPDATE kb_outline_node SET row_version=6 WHERE id=11112");
        });
        assertArrayEquals(JSON.toJSONBytes(prior), JSON.toJSONBytes(current.facts(question)));
        assertEquals(List.of(question), current.usableIds(List.of(question),
                JSON.toJSONString(List.of(Map.of("questionId", question, "rowVersion", 1, "facts", prior)))));
    }

    private void attachRepeatedSourceAndParents(long child) {
        jdbc.update("INSERT INTO kb_source(id,title,source_kind) VALUES (11401,'Shared source','OTHER')");
        jdbc.update("INSERT INTO kb_source_asset(source_id,asset_id,role) VALUES (11401,31,'ORIGINAL'),(11401,31,'EVIDENCE')");
        jdbc.update("""
            INSERT INTO kb_question_source(id,question_id,source_id,question_no,page_from,evidence_asset_id)
            VALUES(11411,?,11401,'1',2,31),(11412,?,11401,'2',3,31)
            """, child, child);
        jdbc.update("INSERT INTO kb_question_asset(question_id,asset_id) VALUES(?,31)", child);
        jdbc.update("""
            UPDATE kb_question SET has_image=TRUE,difficulty_coefficient='0.81234567890123456789',
                stem_html='<p>Original mix</p><img src="kb-asset:31">'
            WHERE id=?
            """, child);
        jdbc.update("""
            INSERT INTO kb_question_derivation(parent_question_id,child_question_id,is_primary,operation,change_note,preserved_note)
            VALUES(11300,?,TRUE,'REPHRASE','Primary variant','Same core'),
                  (11301,?,FALSE,'REPHRASE','Auxiliary variant','Same core')
            """, child, child);
    }

    private SqlSessionTemplate readHistoricalReviewMapper() throws Exception {
        String review = System.getenv("KB_LEGACY_REVIEW_MAPPER_XML");
        String question = System.getenv("KB_LEGACY_QUESTION_MAPPER_XML");
        if (review == null || question == null) {
            return null;
        }
        var factory = new SqlSessionFactoryBean();
        factory.setDataSource(jdbc.getDataSource());
        factory.setMapperLocations(new FileSystemResource(review), new FileSystemResource(question));
        return new SqlSessionTemplate(factory.getObject());
    }

    private void assertApprovalDigestsMatch(List<Long> ids, SqlSessionTemplate legacySession,
            KbReviewMapper legacy, KbReviewMapper current, String collation) {
        var projections = new ArrayList<Map<String, Object>>();
        for (long id : ids) {
            List<Fact> newFacts = current.facts(id);
            List<Fact> oldFacts = legacy == null ? legacyFactsFromSql(newFacts) : legacy.facts(id);
            assertArrayEquals(JSON.toJSONBytes(oldFacts), JSON.toJSONBytes(newFacts), collation + "/" + id);
            KbQuestion currentQuestion = service.get(id);
            String newContent = KbQuestionFingerprint.content(currentQuestion);
            String oldContent = newContent;
            if (legacySession != null) {
                KbQuestionMapper previousQuestions = legacySession.getMapper(KbQuestionMapper.class);
                KbQuestion previous = previousQuestions.selectById(id);
                previous.setKpIds(previousQuestions.selectKpIds(id));
                previous.setAssetIds(previousQuestions.selectAssetIds(id));
                oldContent = KbQuestionFingerprint.content(previous);
                assertEquals(previous.getStoredDifficultyCoefficient(), currentQuestion.getStoredDifficultyCoefficient());
                assertEquals(previous.getStemHtml(), currentQuestion.getStemHtml());
                assertEquals(previous.getAssetIds(), currentQuestion.getAssetIds());
            }
            String before = KbReviewLedger.hash(JSON.toJSONBytes(List.of(oldContent, oldFacts)));
            String after = KbReviewLedger.hash(JSON.toJSONBytes(List.of(newContent, newFacts)));
            assertEquals(before, after, collation + "/" + id);
            projections.add(Map.of("questionId", id, "rowVersion", 1, "contentHash", oldContent, "facts", oldFacts));
        }
        String approvalJson = JSON.toJSONString(projections);
        if (legacy != null) {
            assertEquals(ids, legacy.usableIds(ids, approvalJson), collation);
            assertEquals(ids, legacy.teacherUsableIds(ids, approvalJson, true), collation);
        }
        assertEquals(ids, current.usableIds(ids, approvalJson), collation);
        assertEquals(ids, current.teacherUsableIds(ids, approvalJson, false), collation);
        assertEquals(ids, current.teacherUsableIds(ids, approvalJson, true), collation);
    }

    private List<Fact> legacyFactsFromSql(List<Fact> current) {
        return current.stream().map(fact -> {
            if ("OUTLINE".equals(fact.kind())) {
                return new Fact(fact.kind(), fact.identity(), jdbc.queryForObject("""
                    SELECT CAST(COALESCE(review_stamp,JSON_ARRAY(row_version,status,subject,catalog_kind)) AS CHAR)
                    FROM kb_outline WHERE id=?
                    """, String.class, Long.valueOf(fact.identity())));
            }
            if ("NODE".equals(fact.kind())) {
                long node = Long.parseLong(fact.identity().split(":")[1]);
                return new Fact(fact.kind(), fact.identity(), jdbc.queryForObject("""
                    SELECT CAST(JSON_ARRAY(row_version,outline_id) AS CHAR) FROM kb_outline_node WHERE id=?
                    """, String.class, node));
            }
            return fact;
        }).toList();
    }

    private void assertAutomaticChapters(long sharedManualId) throws Exception {
        jdbc.update("INSERT INTO kb_outline(id,title,catalog_kind,subject,grade,status) VALUES"
                + "(26,'科学目录','TEXTBOOK','SCIENCE','G7','CONFIRMED')");
        jdbc.update("INSERT INTO kb_outline_node(id,outline_id,parent_id,title) VALUES"
                + "(25,20,21,'进阶计算'),(27,26,NULL,'光的传播')");
        jdbc.update("INSERT INTO kb_asset(asset_id,purpose,storage_provider,bucket_name,object_key,original_name,content_type,file_size,sha256,status)"
                + " VALUES(32,'PRODUCT_ORIGINAL','LOCAL_FS','fixture','textbook.pdf','textbook.pdf','application/pdf',1,REPEAT('e',64),'READY'),"
                + "(33,'PRODUCT_ORIGINAL','LOCAL_FS','fixture','textbook-pending.pdf','textbook-pending.pdf','application/pdf',1,REPEAT('f',64),'UPLOADING')");
        jdbc.update("INSERT INTO kb_question(id,row_version,status,subject,title,stem_html,stem_hash) VALUES"
                + "(910,8,'READY','MATH','当前成品题','<p>样例题</p>',REPEAT('d',64)),"
                + "(911,8,'READY','MATH','旧题版本','<p>样例题</p>',REPEAT('d',64)),"
                + "(912,8,'READY','MATH','旧题干摘要','<p>样例题</p>',REPEAT('d',64)),"
                + "(913,8,'DRAFT','MATH','题目草稿','<p>样例题</p>',REPEAT('d',64)),"
                + "(914,8,'READY','MATH','当前成品无冻结题位','<p>样例题</p>',REPEAT('d',64)),"
                + "(915,8,'READY','MATH','范围仅到册','<p>样例题</p>',REPEAT('d',64)),"
                + "(916,8,'READY','MATH','草稿目录','<p>样例题</p>',REPEAT('d',64)),"
                + "(917,8,'READY','MATH','另一学科','<p>样例题</p>',REPEAT('d',64)),"
                + "(918,8,'READY','MATH','未准备好成品','<p>样例题</p>',REPEAT('d',64)),"
                + "(919,8,'READY','MATH','成品仍是草稿','<p>样例题</p>',REPEAT('d',64)),"
                + "(920,8,'READY','MATH','多章成品','<p>样例题</p>',REPEAT('d',64)),"
                + "(921,8,'READY','MATH','手工明确没有章节','<p>样例题</p>',REPEAT('d',64)),"
                + "(922,8,'READY','MATH','手工记录指向草稿目录','<p>样例题</p>',REPEAT('d',64)),"
                + "(923,8,'READY','MATH','旧成品版本','<p>样例题</p>',REPEAT('d',64)),"
                + "(924,8,'READY','MATH','旧作品版本','<p>样例题</p>',REPEAT('d',64)),"
                + "(925,8,'READY','MATH','现成品辅件','<p>样例题</p>',REPEAT('d',64)),"
                + "(926,8,'READY','MATH','暂停作品','<p>样例题</p>',REPEAT('d',64)),"
                + "(927,8,'READY','MATH','新版档案','<p>样例题</p>',REPEAT('d',64)),"
                + "(928,8,'READY','MATH','只有个人副本关联','<p>样例题</p>',REPEAT('d',64)),"
                + "(929,8,'READY','MATH','成品另有草稿章节','<p>样例题</p>',REPEAT('d',64)),"
                + "(930,8,'READY','MATH','V2章节为空值','<p>样例题</p>',REPEAT('d',64))");
        jdbc.update("UPDATE kb_question SET v2_record_json=? WHERE id=921", """
                {"metadata":{"chapterRefs":[]}}
                """);
        jdbc.update("UPDATE kb_question SET v2_record_json=? WHERE id=922", """
                {"metadata":{"chapterRefs":[{"nodeId":"23","role":"PRIMARY"}]}}
                """);
        jdbc.update("UPDATE kb_question SET v2_record_json=? WHERE id=930", """
                {"metadata":{"chapterRefs":null}}
                """);
        installChapterProducts();
        jdbc.update("INSERT INTO kb_product_question(product_id,seq,question_id,question_row_version,stem_hash) VALUES"
                + "(51,1,910,8,REPEAT('d',64)),(51,2,911,7,REPEAT('d',64)),(51,3,912,8,REPEAT('c',64)),"
                + "(51,4,913,8,REPEAT('d',64)),(51,5,921,8,REPEAT('d',64)),(51,6,922,8,REPEAT('d',64)),"
                + "(53,1,915,8,REPEAT('d',64)),(54,1,916,8,REPEAT('d',64)),(55,1,917,8,REPEAT('d',64)),"
                + "(56,1,918,8,REPEAT('d',64)),(57,1,919,8,REPEAT('d',64)),(58,1,920,8,REPEAT('d',64)),"
                + "(59,1,923,8,REPEAT('d',64)),(50,1,924,8,REPEAT('d',64)),(61,1,925,8,REPEAT('d',64)),"
                + "(62,1,926,8,REPEAT('d',64)),(60,1,927,8,REPEAT('d',64)),(51,8,902,8,REPEAT('c',64)),"
                + "(63,1,929,8,REPEAT('d',64)),(51,10,930,8,REPEAT('d',64))");
        jdbc.update("INSERT INTO kb_personal_question_copy(id,owner_id,source_question_id,source_row_version,title,subject,stem_html,stem_text)"
                + " VALUES (928,77,928,8,'个人题','MATH','<p>样例题</p>','样例题')");
        jdbc.update("INSERT INTO kb_question_content(id,personal_question_id) VALUES (7000,928)");
        jdbc.update("INSERT INTO kb_question_content_chapter(content_id,outline_node_id,seq,role) VALUES (7000,25,0,'PRIMARY')");
        jdbc.update("UPDATE kb_question SET status='READY' WHERE id=?", sharedManualId);
        jdbc.update("INSERT INTO kb_product_question(product_id,seq,question_id,question_row_version,stem_hash)"
                + " SELECT 51,7,id,row_version,stem_hash FROM kb_question WHERE id=?", sharedManualId);

        var original = questions.selectById(910L);
        var readback = jdbc.queryForMap("SELECT row_version,status,stem_hash,v2_record_json FROM kb_question WHERE id=910");
        assertEquals(List.of("25"), chapterIds(910, true));
        assertEquals(List.of(), chapterIds(910, false));
        assertEquals(List.of("21", "22"), chapterIds(sharedManualId, true));
        assertEquals(List.of("21"), chapterIds(902, true));
        assertEquals(List.of("25"), chapterIds(927, true));
        assertEquals(List.of(), chapterIds(928, true));
        assertEquals(List.of("25"), chapterIds(929, true));
        assertEquals(List.of("25"), chapterIds(930, true));
        for (long id = 911; id <= 926; id++) {
            assertEquals(List.of(), chapterIds(id, true), "unexpected chapter for question " + id);
        }
        var allIds = LongStream.concat(LongStream.of(902, sharedManualId), LongStream.rangeClosed(910, 930)).boxed().toList();
        var filter = chapterQuery(allIds, 25, true);
        assertIndexedProductQuestionLookup(filter);
        var expectedFromProduct = List.of(930L, 929L, 927L, 910L);
        assertEquals(expectedFromProduct, pagedIds(filter));
        for (int pageSize : List.of(1, 2)) {
            try {
                PageHelper.startPage(1, pageSize);
                var ids = questions.selectTeacherPageIds(filter);
                assertEquals(expectedFromProduct.size(), ((Page<?>) ids).getTotal());
                assertEquals(expectedFromProduct.subList(0, pageSize), ids);
            } finally {
                PageHelper.clearPage();
            }
        }
        filter.useOutlineSubtree(questions.selectOutlineSubtree(21L, 20L));
        filter.setOutlineNodeId(21L);
        assertEquals(List.of(930L, 929L, 927L, 910L, sharedManualId, 902L), pagedIds(filter));
        filter.useProductChapterInference(false);
        assertEquals(List.of(sharedManualId, 902L), pagedIds(filter));
        assertTrue(questions.selectChapterNames(910L, original.getRowVersion() + 1, null, true).isEmpty());
        assertEquals(readback, jdbc.queryForMap("SELECT row_version,status,stem_hash,v2_record_json FROM kb_question WHERE id=910"));
        assertProductChapterPermission();
        assertKnowledgePointChapters(sharedManualId);
        assertLegacyKnowledgePointDirectory();
    }

    private void assertIndexedProductQuestionLookup(KbQuestionQuery filter) throws Exception {
        var mapped = mapperConfiguration.getMappedStatement(KbQuestionMapper.class.getName() + ".selectList");
        var bound = mapped.getBoundSql(filter);
        try (var connection = jdbc.getDataSource().getConnection();
                var explain = connection.prepareStatement("EXPLAIN " + bound.getSql())) {
            new DefaultParameterHandler(mapped, filter, bound).setParameters(explain);
            try (var steps = explain.executeQuery()) {
                while (steps.next()) {
                    if ("pq".equals(steps.getString("table"))) {
                        assertEquals("idx_product_question", steps.getString("key"));
                        return;
                    }
                }
            }
        }
        fail("Expected a reverse lookup of the product question reference");
    }

    private void installChapterProducts() {
        jdbc.update("INSERT INTO kb_product(id,title,asset_id,root_product_id,previous_product_id,version_no) VALUES"
                + "(50,'作品原版',32,NULL,NULL,1),(51,'作品当前',32,50,50,2),(52,'当前成品无冻结题位',32,NULL,NULL,1),"
                + "(53,'整册',32,NULL,NULL,1),(54,'草稿目录成品',32,NULL,NULL,1),(55,'跨学科成品',32,NULL,NULL,1),"
                + "(56,'资产待完成',33,NULL,NULL,1),(57,'草稿成品',32,NULL,NULL,1),(58,'多章成品',32,NULL,NULL,1),"
                + "(59,'旧档案版本',32,NULL,NULL,1),(60,'新版档案',32,59,59,2),(61,'答案补充',32,NULL,NULL,1),"
                + "(62,'暂停作品成品',32,NULL,NULL,1),(63,'含草稿章节成品',32,NULL,NULL,1)");
        jdbc.update("INSERT INTO kb_product_profile(product_id,subject,catalog_status)"
                + " SELECT id,'MATH',IF(id=57,'DRAFT','READY') FROM kb_product WHERE id BETWEEN 50 AND 63");
        jdbc.update("INSERT INTO kb_product_outline_scope(id,product_id,outline_id,scope_kind)"
                + " SELECT id,id,CASE id WHEN 54 THEN 24 WHEN 55 THEN 26 ELSE 20 END,IF(id=53,'WHOLE_BOOK','CHAPTERS')"
                + " FROM kb_product WHERE id BETWEEN 50 AND 63");
        jdbc.update("INSERT INTO kb_product_outline_scope(id,product_id,outline_id,scope_kind) VALUES (64,63,24,'CHAPTERS')");
        jdbc.update("INSERT INTO kb_product_outline_scope_node(scope_id,node_id) VALUES"
                + "(50,25),(51,25),(52,25),(54,23),(55,27),(56,25),(57,25),(58,21),(58,25),"
                + "(59,25),(60,25),(61,25),(62,25),(63,25),(64,23)");
        jdbc.update("INSERT INTO kb_product_work(id,origin_key,main_root_id,title,state,current_version_id,create_by,created_at,updated_at) VALUES"
                + "('fixture-active','fixture-active',50,'当前作品','ACTIVE','fixture-v2','fixture',0,0),"
                + "('fixture-paused','fixture-paused',62,'暂停作品','ATTACHED','fixture-paused-v1','fixture',0,0)");
        jdbc.update("INSERT INTO kb_product_work_version(id,work_id,version_no,operation_key,request_hash,main_product_id,state,create_by,created_at) VALUES"
                + "('fixture-v1','fixture-active',1,'v1',REPEAT('a',64),50,'READY','fixture',0),"
                + "('fixture-v2','fixture-active',2,'v2',REPEAT('a',64),51,'READY','fixture',0),"
                + "('fixture-paused-v1','fixture-paused',1,'v1',REPEAT('a',64),62,'READY','fixture',0)");
        jdbc.update("INSERT INTO kb_product_work_member(id,version_id,product_id,role,answer_for_id) VALUES"
                + "('fixture-main-v1','fixture-v1',50,'MAIN',NULL),('fixture-main-v2','fixture-v2',51,'MAIN',NULL),"
                + "('fixture-answer-v2','fixture-v2',61,'ANSWER_INLINE','fixture-main-v2'),"
                + "('fixture-paused-main','fixture-paused-v1',62,'MAIN',NULL)");
    }

    private void assertProductChapterPermission() {
        try {
            var login = new LoginUser(77L, null, null, Set.of("knowledge:question:list", "knowledge:question:query", "knowledge:outline:query"));
            SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(login, null, List.of()));
            var question = service.get(910L);
            service.includeChapterNames(question);
            assertTrue(question.getChapterNames().isEmpty());
            assertTrue(service.list(chapterQuery(List.of(910L), 25, true)).isEmpty());

            login = new LoginUser(77L, null, null, Set.of("knowledge:question:list", "knowledge:question:query", "knowledge:outline:query", "knowledge:product:query"));
            SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(login, null, List.of()));
            service.includeChapterNames(question);
            assertEquals(List.of(new KbQuestion.ChapterName("25", "进阶计算", "20")), question.getChapterNames());
            assertEquals(List.of(910L), service.list(chapterQuery(List.of(910L), 25, false)).stream().map(KbQuestion::getId).toList());
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private void assertKnowledgePointChapters(long sharedManualId) {
        jdbc.update("INSERT INTO kb_kp(id,name,subject) VALUES (13,'独立数学考点','MATH'),(14,'异科考点','SCIENCE')");
        jdbc.update("INSERT INTO kb_outline_node_kp(node_id,kp_id) VALUES (25,11),(21,12),(25,13),(25,14),(23,13)");
        jdbc.update("INSERT INTO kb_kp_outline(outline_id,kp_id) VALUES (20,11),(20,12),(20,13),(20,14),(24,13)");
        jdbc.update("INSERT INTO kb_question_kp(question_id,kp_id) VALUES (910,13),(914,14),(916,13),(917,13),(920,13),(921,11)");
        assertEquals(List.of("25"), chapterIds(901, false));
        assertEquals(List.of("25"), chapterIds(910, true));
        assertTrue(chapterIds(914, true).isEmpty());
        assertEquals(List.of("25"), chapterIds(916, true));
        assertEquals(List.of("25"), chapterIds(917, true));
        assertTrue(chapterIds(920, true).isEmpty());
        assertEquals(List.of(920L, 914L), pagedIds(chapterQuery(List.of(914L, 920L), 25, true)));
        assertTrue(pagedIds(chapterQuery(List.of(902L, sharedManualId, 921L), 25, true)).isEmpty());
        assertEquals(List.of(sharedManualId, 902L), pagedIds(chapterQuery(List.of(902L, sharedManualId, 921L), 21, true)));
        jdbc.update("INSERT INTO kb_question_kp(question_id,kp_id) VALUES (927,12)");
        assertEquals(List.of("21"), chapterIds(927, false));
        assertTrue(chapterIds(927, true).isEmpty());
        assertTrue(pagedIds(chapterQuery(List.of(927L), 25, true)).isEmpty());
        assertEquals(List.of(927L), pagedIds(chapterQuery(List.of(927L), 21, true)));

        long sharedId = write(8, json("""
                {"intent":"create","clientKey":"shared-inferred-chapter","creationKind":"AUTHORED","authorshipNote":"样例",
                 "stem":"当前共享考点测试题","stemHtml":"<p>当前共享考点测试题</p>","answerHtml":"<p>答案</p>",
                 "metadata":{"subject":"MATH","questionType":"FILL","contentKind":"EXERCISE","kpIds":["13"]}}
                """)).getQuestionId();
        jdbc.update("UPDATE kb_question SET status='READY' WHERE id=?", sharedId);
        jdbc.update("DELETE FROM kb_question_kp WHERE question_id=?", sharedId);
        jdbc.update("INSERT INTO kb_question_kp(question_id,kp_id) VALUES (?,12)", sharedId);
        jdbc.update("INSERT INTO kb_product_question(product_id,seq,question_id,question_row_version,stem_hash)"
                + " SELECT 53,2,id,row_version,stem_hash FROM kb_question WHERE id=?", sharedId);
        var current = questions.selectById(sharedId);
        assertNotNull(current.getContentRevisionId());
        assertEquals(List.of("25"), chapterIds(sharedId, true));
        assertEquals(List.of(910L, 901L), pagedIds(chapterQuery(List.of(sharedId, 910L, 901L), 25, true)));
        assertEquals(List.of(sharedId), pagedIds(chapterQuery(List.of(sharedId), 21, true)));
        assertTrue(questions.selectChapterNames(sharedId, current.getRowVersion(), current.getContentRevisionId() + 1, true).isEmpty());
        assertTrue(questions.selectChapterNames(sharedId, current.getRowVersion(), null, true).isEmpty());
        jdbc.update("INSERT INTO kb_product_question(product_id,seq,question_id,question_row_version,stem_hash)"
                + " SELECT 51,9,id,row_version,stem_hash FROM kb_question WHERE id=?", sharedId);
        assertEquals(List.of(sharedId), pagedIds(chapterQuery(List.of(sharedId), 25, true)));
        assertTrue(pagedIds(chapterQuery(List.of(sharedId), 25, false)).isEmpty());
        jdbc.update("INSERT INTO kb_outline_node_kp(node_id,kp_id) VALUES (21,13)");
        assertTrue(chapterIds(sharedId, true).isEmpty());
        assertTrue(pagedIds(chapterQuery(List.of(sharedId), 25, true)).isEmpty());
        assertEquals(List.of(sharedId), pagedIds(chapterQuery(List.of(sharedId), 21, true)));
    }

    private void assertLegacyKnowledgePointDirectory() {
        jdbc.update("INSERT INTO kb_outline(id,title,catalog_kind,subject,grade,status) VALUES"
                + "(28,'另一册数学','TEXTBOOK','MATH','G8','CONFIRMED')");
        jdbc.update("INSERT INTO kb_outline_node(id,outline_id,title) VALUES (29,28,'另一册数学的章节')");
        jdbc.update("INSERT INTO kb_kp(id,name,subject) VALUES (15,'只关联整册的考点','MATH'),(16,'跨册跨章节考点','MATH')");
        jdbc.update("INSERT INTO kb_kp_outline(outline_id,kp_id) VALUES (20,15),(28,15),(20,16),(28,16)");
        jdbc.update("INSERT INTO kb_outline_node_kp(node_id,kp_id) VALUES (21,16),(25,16),(29,16)");
        jdbc.update("INSERT INTO kb_question(id,row_version,status,subject,title,stem_html,stem_hash) VALUES"
                + "(940,8,'READY','MATH','旧考点只关联整册','<p>样例题</p>',REPEAT('d',64)),"
                + "(941,8,'READY','MATH','旧考点跨册跨章节','<p>样例题</p>',REPEAT('d',64))");
        jdbc.update("INSERT INTO kb_question_kp(question_id,kp_id) VALUES (940,15),(941,16)");
        assertTrue(chapterIds(940, true).isEmpty());
        assertTrue(chapterIds(941, true).isEmpty());
        for (boolean inferProductChapters : List.of(false, true)) {
            var query = new KbQuestionQuery();
            query.setPurpose("MAINTENANCE");
            query.setIds(List.of(940L, 941L));
            query.useProductChapterInference(inferProductChapters);
            query.setGrade("G7");
            assertEquals(List.of(941L, 940L), pagedIds(query));
            query.setGrade("G8");
            assertEquals(List.of(941L, 940L), pagedIds(query));
            query.setGrade(null);
            query.setOutlineId(20L);
            assertEquals(List.of(941L, 940L), pagedIds(query));
            query.setOutlineNodeId(21L);
            assertEquals(List.of(941L), pagedIds(query));
            query.setOutlineNodeId(25L);
            assertEquals(List.of(941L), pagedIds(query));
            query.setOutlineId(28L);
            query.setOutlineNodeId(null);
            assertEquals(List.of(941L, 940L), pagedIds(query));
            query.setOutlineNodeId(29L);
            assertEquals(List.of(941L), pagedIds(query));
        }
    }

    private List<String> chapterIds(long questionId, boolean allowProductInference) {
        var question = questions.selectById(questionId);
        return questions.selectChapterNames(questionId, question.getRowVersion(), question.getContentRevisionId(), allowProductInference)
                .stream().map(KbQuestion.ChapterName::id).toList();
    }

    private static KbQuestionQuery chapterQuery(List<Long> ids, long nodeId, boolean allowProductInference) {
        var query = new KbQuestionQuery();
        query.setPurpose("MAINTENANCE");
        query.setIds(ids);
        query.setOutlineId(20L);
        query.setOutlineNodeId(nodeId);
        query.useProductChapterInference(allowProductInference);
        return query;
    }

    private void failLateAndCheckRollback(ObjectNode original, long id) {
        var before = service.get(id);
        jdbc.execute("""
                CREATE TRIGGER qcompat_force_revision_failure BEFORE INSERT ON kb_question_content_method
                FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'isolated rollback fixture'
                """);
        var invalid = original.deepCopy().put("clientKey", "rollback-fixture");
        assertThrows(DataAccessException.class, () -> write(6, invalid));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM kb_import_identity WHERE client_key='rollback-fixture'", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM kb_import_item WHERE batch_id=1 AND item_order=6", Integer.class));
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM kb_question_content", Integer.class));
        assertEquals(4, jdbc.queryForObject("SELECT COUNT(*) FROM kb_question", Integer.class));
        assertThrows(DataAccessException.class, () -> write(6, patch(id, before.getRowVersion(), """
                {"metadata":{"title":"事务失败的标题","methods":[{"name":"算术","role":"MAIN"}]}}
                """)));
        assertEquals(before.getTitle(), service.get(id).getTitle());
        assertEquals(before.getRowVersion(), service.get(id).getRowVersion());
        assertEquals(before.getContentRevisionId(), service.get(id).getContentRevisionId());
        jdbc.execute("DROP TRIGGER qcompat_force_revision_failure");
    }

    private void assertLegacyReads() {
        var legacy = service.get(902L);
        legacy.includeReadRecord();
        assertNull(legacy.getContentRevisionId());
        assertEquals("READY", legacy.getStatus());
        assertEquals(8L, legacy.getRowVersion());
        assertEquals(2, legacy.getQuestionV2().getJSONObject("metadata").getIntValue("difficultyLevel"));
        checkChapterProjection(legacy, List.of(new KbQuestion.ChapterName("21", "单价和总价", "20")));
        var oldQuery = query();
        oldQuery.setDifficultyLevels(List.of(2));
        oldQuery.setMethodCode("LEGACY_METHOD");
        assertEquals(List.of(902L), pagedIds(oldQuery));
        assertEquals(8L, service.get(901L).getRowVersion());
        assertNull(service.get(901L).getV2RecordJson());
        assertEquals(409, assertThrows(ServiceException.class,
                () -> write(7, patch(901, 8, "{\"metadata\":{\"title\":\"历史题只读回退\"}}"))).getCode());
        assertNull(content.publicHead(902));
        assertNull(content.publicHead(901));
    }

    private void checkChapterProjection(KbQuestion question, List<KbQuestion.ChapterName> expected) {
        try {
            var login = new LoginUser(77L, null, null, Set.of("knowledge:question:query"));
            SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(login, null));
            service.includeChapterNames(question);
            assertTrue(question.getChapterNames().isEmpty());

            login = new LoginUser(77L, null, null, Set.of("knowledge:question:query", "knowledge:outline:query"));
            SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(login, null));
            service.includeChapterNames(question);
            assertEquals(expected, question.getChapterNames());
            assertTrue(questions.selectChapterNames(question.getId(), question.getRowVersion() + 1,
                    question.getContentRevisionId(), false).isEmpty());
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private List<Long> pagedIds(KbQuestionQuery query) {
        try {
            PageHelper.startPage(1, 10);
            var rows = questions.selectList(query);
            assertEquals(rows.size(), ((Page<?>) rows).getTotal());
            return rows.stream().map(KbQuestion::getId).toList();
        } finally {
            PageHelper.clearPage();
        }
    }

    private static KbQuestionQuery query() {
        var query = new KbQuestionQuery();
        query.setPurpose("MAINTENANCE");
        query.setKpId(11L);
        query.setExpand(false);
        query.setGrade("G7");
        query.setOutlineNodeId(21L);
        query.setDifficultyLevels(List.of(3));
        query.setMethodCode("EQUATION");
        query.setMethodRole("MAIN");
        return query;
    }

    private static ObjectNode patch(long id, long version, String data) {
        return json(data).put("intent", "update").put("clientKey", "update-" + version)
                .put("questionId", Long.toString(id)).put("rowVersion", Long.toString(version));
    }

    private com.ruoyi.knowledge.importing.domain.KbImportItem write(int order, ObjectNode record) {
        if (record.has("metadata") && "update".equals(record.path("intent").asString()))
            QuestionV2Extensions.validateCreateOnly(record.path("metadata"), record.path("clientKey").asString());
        return tx.execute(status -> writer.write(batch, order, record, json("{}"), Map.of("answer-diagram", 31L)));
    }

    private void installFixture() throws Exception {
        String url = System.getenv("KB_SHARED_TEST_JDBC_URL");
        assertTrue(url.matches("jdbc:mysql://127\\.0\\.0\\.1:(44131|4416[1-9]|45211)/qcompat_server_[a-z0-9_]+"));
        var data = new DriverManagerDataSource(url, "root", "");
        jdbc = new JdbcTemplate(data);
        tx = new TransactionTemplate(new DataSourceTransactionManager(data));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE()", Integer.class));
        for (String sql : List.of("ry_20260417.sql", "knowledge-assets.sql", "knowledge-upload-recovery.sql", "knowledge.sql", "knowledge-import-resume.sql",
                "knowledge-content-classification.sql", "knowledge-question-layout.sql", "knowledge-layout-experience.sql",
                "knowledge-kp-hierarchy.sql",
                "knowledge-textbook-dictionaries.sql", "knowledge-kp-textbook-bindings.sql", "knowledge-catalog.sql",
                "knowledge-prd108-v2-contracts.sql", "knowledge-question-v2-extensions-20261204.sql",
                "knowledge-personal-question-20261205.sql", "knowledge-personal-question-intake-20261229.sql",
                "knowledge-product-library-20261107.sql",
                "knowledge-prd108-outline-coverage.sql", "knowledge-outline-verification-20261130.sql")) script(sql);
        jdbc.update("INSERT INTO kb_kp(id,name,subject) VALUES (11,'数量关系','MATH'),(12,'运算','MATH')");
        jdbc.update("INSERT INTO kb_outline(id,title,catalog_kind,subject,grade,status) VALUES"
                + "(20,'数学','TEXTBOOK','MATH','G7','CONFIRMED'),(24,'草稿目录','TEXTBOOK','MATH','G7','DRAFT')");
        jdbc.update("INSERT INTO kb_outline_node(id,outline_id,title) VALUES"
                + "(21,20,'单价和总价'),(22,20,'整数减法'),(23,24,'草稿章名')");
        jdbc.update("INSERT INTO kb_asset(asset_id,purpose,storage_provider,bucket_name,object_key,original_name,content_type,file_size,sha256,status)"
                + " VALUES(31,'QUESTION_IMAGE','LOCAL_FS','fixture','fixture.png','fixture.png','image/png',1,REPEAT('a',64),'READY')");
        jdbc.update("INSERT INTO kb_question(id,row_version,status,subject,title,stem_html,stem_hash) VALUES"
                + "(901,8,'READY','MATH','v1','<p>旧题</p>',REPEAT('b',64)),(902,8,'READY','MATH','v2','<p>旧题</p>',REPEAT('c',64))");
        jdbc.update("UPDATE kb_question SET v2_record_json=? WHERE id=902", """
                {"stem":"旧题","stemHtml":"<p>旧题</p>","metadata":{"kpIds":["11"],"difficultyLevel":2,
                 "difficultySource":"MANUAL","methods":[{"name":"旧解法","role":"MAIN","methodCode":"LEGACY_METHOD"}],
                 "chapterRefs":[{"nodeId":"21","role":"PRIMARY"},{"nodeId":"23","role":"SECONDARY"}]}}
                """);
        jdbc.update("INSERT INTO kb_question_kp(question_id,kp_id) VALUES(901,11),(902,11)");
        jdbc.update("INSERT INTO kb_import_batch(batch_id,idempotency_key,request_fingerprint,status,create_by,claim_token,lease_until)"
                + " VALUES(1,'fixture',REPEAT('a',64),'PROCESSING',?,'fixture-token',NOW()+INTERVAL 10 MINUTE)", ACTOR);
    }

    private void script(String name) throws Exception {
        String sql = Files.readString(Path.of("..", "sql", name));
        if (name.equals("knowledge-prd108-v2-contracts.sql")) {
            // The current baseline already creates these two schema objects.
            sql = sql.replaceFirst("(?s)ALTER TABLE kb_question ADD COLUMN difficulty_coefficient[^;]+;", "")
                    .replaceFirst("(?s)ALTER TABLE kb_question ADD CONSTRAINT chk_question_difficulty_coefficient[^;]+;", "");
        }
        try (var connection = jdbc.getDataSource().getConnection()) {
            ScriptUtils.executeSqlScript(connection,
                    new EncodedResource(new ByteArrayResource(sql.getBytes(StandardCharsets.UTF_8), name), StandardCharsets.UTF_8));
        }
    }

    private void prepareWriter() throws Exception {
        var factory = new SqlSessionFactoryBean();
        factory.setDataSource(jdbc.getDataSource());
        factory.setMapperLocations(new ClassPathResource("mapper/knowledge/KbQuestionMapper.xml"),
                new ClassPathResource("mapper/knowledge/KbKpMapper.xml"),
                new ClassPathResource("mapper/knowledge/PersonalQuestionMapper.xml"),
                new ClassPathResource("mapper/knowledge/KbReviewMapper.xml"),
                new ClassPathResource("mapper/knowledge/KbAutomaticReviewMapper.xml"),
                new ClassPathResource("mapper/knowledge/KbImportMapper.xml"),
                new ClassPathResource("mapper/knowledge/KbAssetMapper.xml"),
                new ClassPathResource("mapper/knowledge/KbOutlineMapper.xml"),
                new ClassPathResource("mapper/knowledge/KbOutlineNodeMapper.xml"));
        var interceptor = new PageInterceptor();
        var props = new Properties();
        props.setProperty("helperDialect", "mysql");
        interceptor.setProperties(props);
        factory.setPlugins(interceptor);
        var sessions = factory.getObject();
        mapperConfiguration = sessions.getConfiguration();
        mapperConfiguration.addMapper(QuestionV2Mapper.class);
        mapperConfiguration.addMapper(QuestionSharedContentMapper.class);
        session = new SqlSessionTemplate(sessions);
        questions = session.getMapper(KbQuestionMapper.class);
        personal = session.getMapper(com.ruoyi.knowledge.mapper.PersonalQuestionMapper.class);
        points = session.getMapper(KbKpMapper.class);
        revisions = session.getMapper(QuestionV2Mapper.class);
        content = session.getMapper(QuestionSharedContentMapper.class);
        var shared = new QuestionSharedContentService(content);
        var assets = mock(IKbAssetService.class);
        var diagram = new KbAsset();
        diagram.setAssetId(31L);
        diagram.setPurpose("QUESTION_IMAGE");
        diagram.setContentType("image/png");
        diagram.setSha256("a".repeat(64));
        when(assets.requireReady(31L)).thenReturn(diagram);
        service = new KbQuestionServiceImpl(questions, session.getMapper(KbKpMapper.class), mock(IKbKpService.class),
                assets, mock(KbOccurrenceMapper.class), mock(KnowledgeDictionary.class), mock(KbReviewService.class), shared);
        writer = new QuestionV2Writer(session.getMapper(KbImportMapper.class), session.getMapper(QuestionV2Mapper.class),
                service, mock(IKbSourceService.class), assets, new KbHtmlCodec(), shared);
        batch = new KbImportBatch();
        batch.setBatchId(1L);
        batch.setClaimToken("fixture-token");
        batch.setCreateBy(ACTOR);
    }

    private static ObjectNode json(String value) {
        return (ObjectNode) QuestionV2Validator.JSON.readTree(value);
    }
}
