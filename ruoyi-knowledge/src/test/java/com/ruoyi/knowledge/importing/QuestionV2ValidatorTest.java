package com.ruoyi.knowledge.importing;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.ruoyi.common.core.domain.model.LoginUser;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.importing.mapper.KbImportMapper;
import com.ruoyi.knowledge.storage.IKbAssetService;
import java.io.IOException;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import tools.jackson.databind.node.ObjectNode;

class QuestionV2ValidatorTest {
    private final QuestionV2Validator validator = new QuestionV2Validator();

    @Test
    void anImportOnlyAccountCannotRevisePublicQuestions() throws IOException {
        var root = fixture();
        var request = (ObjectNode) root.path("request");
        request.put("origin", "local-development");
        var record = (ObjectNode) request.path("records").get(0);
        record.put("intent", "update").put("questionId", "23").put("rowVersion", "1");
        var batches = mock(KbImportMapper.class);
        var intake = new QuestionIntakeService(null, validator, null, null, mock(IKbAssetService.class),
                batches, null, null, null, null);
        var login = new LoginUser(77L, null, null, Set.of("knowledge:import:execute"));
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(login, null));
        try {
            var error = assertThrows(ServiceException.class,
                    () -> intake.submit(QuestionV2Validator.JSON.writeValueAsBytes(root), null));
            assertEquals(403, error.getCode());
            verifyNoInteractions(batches);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Test
    void relationshipRevisionRequiresAdminBeforePersistingEvenWithOrdinaryEditPermission() {
        var root = relationshipFixture();
        var batches = mock(KbImportMapper.class);
        var intake = new QuestionIntakeService(null, validator, null, null, mock(IKbAssetService.class),
                batches, null, null, null, null);
        var login = new LoginUser(77L, null, null, Set.of("knowledge:import:execute", "knowledge:question:edit"));
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(login, null));
        try {
            var error = assertThrows(ServiceException.class,
                    () -> intake.submit(QuestionV2Validator.JSON.writeValueAsBytes(root), null));
            assertEquals(403, error.getCode());
            verifyNoInteractions(batches);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Test
    void relationshipRevisionRequiresExplicitShapeAndPreservesExistingUpdateBoundary() {
        var root = relationshipFixture();
        assertDoesNotThrow(() -> validator.validate(root));
        var record = (ObjectNode) root.path("request").path("records").get(0);
        var metadata = (ObjectNode) record.path("metadata");
        metadata.put("primaryKpId", "9");
        assertEquals(400, assertThrows(ServiceException.class, () -> validator.validate(root)).getCode());
        metadata.putNull("primaryKpId");
        metadata.putArray("chapterRefs").addObject().put("nodeId", "8").put("role", "SECONDARY");
        assertEquals(400, assertThrows(ServiceException.class, () -> validator.validate(root)).getCode());
        metadata.putArray("chapterRefs");
        assertDoesNotThrow(() -> validator.validate(root));
        record.put("intent", "update").remove("expectedContentRevisionId");
        assertEquals(400, assertThrows(ServiceException.class, () -> validator.validate(root)).getCode());
    }

    private static ObjectNode relationshipFixture() {
        return (ObjectNode) QuestionV2Validator.JSON.readTree("""
                {"schemaVersion":"question-intake/v2","request":{"schemaVersion":"kb-question-records/v2",
                  "origin":"local-fixture","idempotencyKey":"test-key","records":[
                  {"intent":"reviseLinks","clientKey":"test-row","questionId":"8","rowVersion":"0",
                   "expectedContentRevisionId":"9007199254740993",
                   "metadata":{"kpIds":["3"],"primaryKpId":"3","chapterRefs":[{"nodeId":"8","role":"PRIMARY"}]}}]},
                 "intake":[{"clientKey":"test-row"}]}
                """);
    }

    @Test
    void acceptsFiveBandMetadataOnlyOnNewQuestionsAndChecksSource() throws IOException {
        var root = fixture();
        var record = (ObjectNode) root.path("request").path("records").get(0);
        var metadata = (ObjectNode) record.path("metadata");
        metadata.put("difficultySource", "SOURCE_COEFFICIENT");
        var boundaries = java.util.Map.of("0.3", 5, "0.5", 4, "0.8", 3, "0.9", 2, "1", 1);
        boundaries.forEach((coefficient, level) -> {
            metadata.put("difficultyCoefficient", new java.math.BigDecimal(coefficient));
            metadata.put("difficultyLevel", level);
            assertDoesNotThrow(() -> validator.validate(root));
        });
        metadata.put("difficultyCoefficient", new java.math.BigDecimal("0.8"));
        metadata.put("difficultyLevel", 2);
        assertTrue(assertThrows(ServiceException.class, () -> validator.validate(root)).getMessage().contains("区间"));
        metadata.put("difficultyLevel", 3);
        ((ObjectNode) root.path("request")).put("origin", "local-development");
        record.put("intent", "update");
        record.put("questionId", "23");
        record.put("rowVersion", "1");
        assertTrue(assertThrows(ServiceException.class, () -> validator.validate(root)).getMessage().contains("新增或派生"));
    }

    @Test
    void acceptsLearningMetadataButRejectsUnboundPrimaryAndDuplicateChapters() throws IOException {
        var root = fixture();
        var metadata = (ObjectNode) root.path("request").path("records").get(0).path("metadata");
        metadata.putArray("kpIds").add("300");
        metadata.put("primaryKpId", "300");
        metadata.put("contextType", "EXPERIMENT");
        metadata.putArray("methods").addObject().put("name", "控制变量法").put("methodCode", "CONTROL_VARIABLES");
        var chapters = metadata.putArray("chapterRefs");
        chapters.addObject().put("nodeId", "305").put("role", "PRIMARY");
        assertDoesNotThrow(() -> validator.validate(root));
        metadata.put("primaryKpId", "301");
        assertTrue(assertThrows(ServiceException.class, () -> validator.validate(root)).getMessage().contains("primaryKpId"));
        metadata.put("primaryKpId", "300");
        chapters.addObject().put("nodeId", "305").put("role", "SECONDARY");
        assertTrue(assertThrows(ServiceException.class, () -> validator.validate(root)).getMessage().contains("重复"));
    }

    @Test
    void acceptsWenzhouQuestion29WithTwoOrderedPartsAndOnlyOneKnownScore() throws IOException {
        var root = fixture();
        var result = validator.validate(root);
        var record = result.request().path("records").get(0);
        var parts = record.path("items");
        assertEquals("q29-1", parts.get(0).path("key").asString());
        assertEquals("q29-2", parts.get(1).path("key").asString());
        assertEquals("C", parts.get(0).path("options").get(2).path("key").asString());
        assertEquals(4, result.resources().size());
        var scores = result.evidence().get(record.path("clientKey").asString()).path("examOccurrence");
        assertFalse(scores.hasNonNull("score"));
        assertEquals(1, scores.path("partScores").size());
        assertEquals("q29-2", scores.path("partScores").get(0).path("partKey").asString());
        assertEquals(3, scores.path("partScores").get(0).path("score").intValue());
    }

    @Test
    void rejectsMissingChoiceOptionsUnknownPartAndInconsistentTotal() throws IOException {
        var root = fixture();
        var choice = (ObjectNode) root.path("request").path("records").get(0).path("items").get(0);
        choice.remove("options");
        assertTrue(assertThrows(ServiceException.class, () -> validator.validate(root)).getMessage().contains("options"));

        var scoreRoot = fixture();
        var occurrence = (ObjectNode) scoreRoot.path("intake").get(0).path("examOccurrence");
        var part = (ObjectNode) occurrence.path("partScores").get(0);
        part.put("partKey", "q29-unknown");
        assertTrue(assertThrows(ServiceException.class, () -> validator.validate(scoreRoot)).getMessage().contains("partKey"));
        part.put("partKey", "q29-2");
        occurrence.put("score", 2);
        assertTrue(assertThrows(ServiceException.class, () -> validator.validate(scoreRoot)).getMessage().contains("合计"));
        occurrence.remove("score");
        part.put("score", new java.math.BigDecimal("3.001"));
        assertTrue(assertThrows(ServiceException.class, () -> validator.validate(scoreRoot)).getMessage().contains("两位小数"));
    }

    @Test
    void rejectsUnboundImageAndDifferentMathematicalValue() throws IOException {
        var root = fixture();
        var choice = (ObjectNode) root.path("request").path("records").get(0).path("items").get(0).path("options").get(0);
        choice.put("html", "<img src='unbound.png'>");
        assertTrue(assertThrows(ServiceException.class, () -> validator.validate(root)).getMessage().contains("未登记题图"));
        var math = fixture();
        var record = (ObjectNode) math.path("request").path("records").get(0);
        record.put("stem", "23");
        record.put("stemHtml", "<p>2<sup>3</sup></p>");
        assertTrue(assertThrows(ServiceException.class, () -> validator.validate(math)).getMessage().contains("数学或表格"));
    }

    @Test
    void indexRemovesProsePunctuationAndPreservesMathAndScience() {
        assertEquals("小思提出河水清澈可以直接喝请说明理由",
                QuestionV2Validator.index("小思提出：“河水清澈，可以直接喝！”；请说明理由？"));
        assertEquals("面积比3:2坐标(1.25,-.5)求5!和x²角30°15′20″温度37°C",
                QuestionV2Validator.index("面积比３：２；坐标（１．２５，－．５）。求５！和 x²，角30°15′20″；温度37°C。"));
        assertEquals("x^2+½=3.5a!=b?+2=3Na₂SO₄",
                QuestionV2Validator.index("x^2+½=3.5； a!=b。 ?+2=3；Na₂SO₄。"));
        assertEquals("矩阵[1,2;3,4]", QuestionV2Validator.index("矩阵［１，２； ３，４］。"));
    }

    @Test
    void deriveAcceptsSeparateDetailsAndRejectsIncompleteNotesOrDuplicateParents() throws IOException {
        var root = fixture();
        var request = (ObjectNode) root.path("request");
        request.put("origin", "local-development");
        var record = (ObjectNode) request.path("records").get(0);
        record.put("intent", "derive");
        record.put("creationKind", "DERIVED");
        record.put("parentId", "40");
        record.put("expectedParentRowVersion", "0");
        record.put("expectedParentContentHash", "a".repeat(64));
        validator.validate(root);

        var details = record.putObject("derivation");
        details.put("operation", "CONDITION");
        details.put("changeNote", "改为观察清澈河水");
        details.put("preservedNote", "保留实验考点");
        var parents = details.putArray("auxiliaryParentIds");
        parents.add("41");

        validator.validate(root);
        assertEquals(java.util.List.of(41L), QuestionV2Validator.derivation(record, 40, "test").auxiliaryParentIds());
        parents.add("40");
        assertTrue(assertThrows(ServiceException.class, () -> validator.validate(root)).getMessage().contains("主母题"));
        parents.remove(1);
        details.put("preservedNote", " ");
        assertTrue(assertThrows(ServiceException.class, () -> validator.validate(root)).getMessage().contains("preservedNote"));

        record.put("intent", "create");
        record.remove(java.util.List.of("parentId", "expectedParentRowVersion", "expectedParentContentHash"));
        assertTrue(assertThrows(ServiceException.class, () -> validator.validate(root)).getMessage().contains("派生时提交"));
    }

    @Test
    void optionalCoefficientIsAUnitIntervalNumberIndependentOfLevel() throws IOException {
        var root = fixture();
        ObjectNode metadata = (ObjectNode) root.at("/request/records/0/metadata");
        for (String value : java.util.List.of("0", "1", "0.123456789012345678901234567890123456789", "null")) {
            metadata.set("difficultyCoefficient", QuestionV2Validator.JSON.readTree(value));
            assertDoesNotThrow(() -> validator.validate(root), value);
        }
        for (String value : java.util.List.of("-0.001", "1.00000000000000000000000001", "true", "\"0.5\"", "[]")) {
            metadata.set("difficultyCoefficient", QuestionV2Validator.JSON.readTree(value));
            assertTrue(assertThrows(ServiceException.class, () -> validator.validate(root)).getMessage()
                    .contains("difficultyCoefficient"), value);
        }
    }

    @Test
    void reasonIsOnlyAcceptedForNewSingleOrTwoPartCalculations() {
        var root = (ObjectNode) QuestionV2Validator.JSON.readTree("""
                {"schemaVersion":"question-intake/v2",
                 "request":{"schemaVersion":"kb-question-records/v2","idempotencyKey":"test","records":[
                  {"clientKey":"calc","intent":"create","creationKind":"AUTHORED","authorshipNote":"自编练习",
                   "stem":"3+4","stemHtml":"<p>3+4</p>","shortCalculationReason":"原件只有一个独立计算题",
                   "metadata":{"subject":"MATH","questionType":"CALCULATION","contentKind":"EXERCISE","kpIds":["1"]}}]},
                 "intake":[{"clientKey":"calc"}]}
                """);
        var record = (ObjectNode) root.at("/request/records/0");
        var metadata = (ObjectNode) record.path("metadata");
        validator.validate(root);
        metadata.put("questionType", "FILL");
        assertTrue(assertThrows(ServiceException.class,
                () -> validator.validate(root)).getMessage().contains("shortCalculationReason"));
        metadata.put("questionType", "CALCULATION");
        record.put("shortCalculationReason", " ");
        assertTrue(assertThrows(ServiceException.class,
                () -> validator.validate(root)).getMessage().contains("shortCalculationReason"));
        record.put("shortCalculationReason", "原件只有两小题");
        metadata.put("unitKind", "GROUP");
        var items = record.putArray("items");
        for (int i = 1; i <= 2; i++) {
            items.addObject().put("key", "calc-" + i).put("questionType", "CALCULATION")
                    .put("stem", "3+" + i).put("stemHtml", "<p>3+" + i + "</p>");
        }
        validator.validate(root);
        items.addObject().put("key", "calc-3").put("questionType", "CALCULATION")
                .put("stem", "3+3").put("stemHtml", "<p>3+3</p>");
        assertTrue(assertThrows(ServiceException.class,
                () -> validator.validate(root)).getMessage().contains("shortCalculationReason"));
    }

    private ObjectNode fixture() throws IOException {
        try (var bytes = getClass().getResourceAsStream("/question-intake/wenzhou-q29-v2.json")) {
            assertNotNull(bytes);
            return (ObjectNode) QuestionV2Validator.JSON.readTree(bytes.readAllBytes());
        }
    }
}
