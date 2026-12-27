package com.ruoyi.knowledge.teachergrading;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.ruoyi.common.core.domain.entity.SysUser;
import com.ruoyi.common.core.domain.model.LoginUser;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.mapper.KbCompositionMapper;
import com.ruoyi.knowledge.mapper.PersonalStudentMapper;
import com.ruoyi.knowledge.mapper.TeacherGradingMapper;
import com.ruoyi.knowledge.personalstudent.PersonalStudentModels.Row;
import com.ruoyi.knowledge.review.KbReviewService;
import com.ruoyi.knowledge.teachergrading.GradingJournal.Child;
import com.ruoyi.knowledge.teachergrading.GradingJournal.Event;
import com.ruoyi.knowledge.teachergrading.GradingJournal.Header;
import com.ruoyi.knowledge.teachergrading.GradingJournal.Question;
import com.ruoyi.knowledge.teachergrading.GradingJournal.Receipt;
import com.ruoyi.knowledge.teachergrading.GradingJournal.Response;
import com.ruoyi.knowledge.teachergrading.GradingJournal.ResponseKey;
import com.ruoyi.knowledge.teachergrading.GradingJournal.Stats;
import com.ruoyi.knowledge.teachergrading.TeacherGradingModels.Edit;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

class TeacherGradingServiceTest {
    private static final String TIME = "2026-12-20T09:30:00";
    private static final String INITIAL = """
            {"eventKey":"e1","studentId":"42","action":"INITIAL","title":"周练","subject":"MATH",
            "sourceRef":"reviewed-grading-1","submittedAt":"2026-12-20T09:30",
            "items":[{"positionKey":"1","answer":"5","judgement":"WRONG","earnedScore":0,"maxScore":2,
            "errorReasons":["计算","计算","审题"]}]}
            """;
    private static final String CHANGE = """
            {"eventKey":"e2","studentId":"42","action":"CORRECTION","id":"11","expectedVersion":1,
            "submittedAt":"2026-12-20T10:00","items":[{"targetId":"12","positionKey":"1","answer":"6",
            "judgement":"CORRECT","earnedScore":2,"maxScore":2}]}
            """;
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Child FIRST = new Child(12, "ANSWER_VALUE", "answer", 1, "5");
    private final TeacherGradingMapper mapper = mock(TeacherGradingMapper.class);
    private final PersonalStudentMapper students = mock(PersonalStudentMapper.class);
    private final KbReviewService reviews = mock(KbReviewService.class);
    private final KbCompositionMapper compositions = mock(KbCompositionMapper.class);
    private final GradingQuestionBindings bindings = new GradingQuestionBindings(mapper, reviews, compositions);
    private final TeacherGradingSources sources = mock(TeacherGradingSources.class);
    private final TeacherGradingService service = new TeacherGradingService(mapper, students, bindings, sources);

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void refusesCrossTeacherReplayReadAndWriteAndInactiveSessions() {
        login(4);
        Edit edit = command(INITIAL);
        when(mapper.lockOwner(4)).thenReturn(null, 4L);
        error(403, () -> service.save(edit));
        error(404, () -> service.save(edit));
        error(404, () -> service.summary(42));
        error(404, () -> service.get(11, 1));
        verify(mapper, never()).byEvent(4, "e1");
        verify(mapper, never()).appendEvent(anyLong(), any());
        when(mapper.list(4, 42L, null)).thenReturn(List.of());
        assertTrue(service.list(1, 20, 42L, null).rows().isEmpty());
        verify(mapper, never()).totals(anyLong(), anyList(), any());
        error(400, () -> service.list(1, 101, null, null));
        error(400, () -> service.list(0, 1, null, null));
    }

    @Test
    void firstSavePersistsOneResponseAndDeduplicatedChildren() {
        owned(1);
        Edit edit = command(INITIAL);
        when(mapper.appendEvent(eq(3L), any())).thenAnswer(call -> {
            Event event = call.getArgument(1);
            assertNull(event.recordId);
            assertEquals("EVENT", event.kind);
            event.id = 11L;
            return 1;
        });
        when(mapper.appendResponses(eq(3L), eq(11L), eq(1), any(), anyList())).thenReturn(1);
        when(mapper.keys(3, 11, 1)).thenReturn(List.of(new ResponseKey(12, 1)));
        var children = List.of(FIRST, new Child(12, "ERROR_REASON", "计算", 1, "计算"),
                new Child(12, "ERROR_REASON", "审题", 2, "审题"));
        when(mapper.appendChildren(3, 42, 11, 1, children)).thenReturn(3);
        when(mapper.children(3, 11, 1)).thenReturn(children);
        var result = service.save(edit);
        assertEquals("11", result.id());
        assertEquals("12", result.items().get(0).id());
        assertEquals(List.of("计算", "审题"), result.items().get(0).errorReasons());
        assertEquals(1, result.wrong());
        verifyNoInteractions(reviews, compositions);
    }

    @Test
    void exactReplayReturnsOriginalVersionAfterChangesAndNewSourceKeyIsReserved() {
        owned(3);
        Edit edit = command(INITIAL);
        Receipt receipt = new Receipt(11, 1, GradingRules.fingerprint(edit));
        when(mapper.byEvent(3, "e1")).thenReturn(receipt);
        assertEquals(1, service.save(edit).version());
        verify(mapper, never()).appendEvent(anyLong(), any());
        error(409, () -> service.save(command(INITIAL.replace("周练", "月练"))));
        when(mapper.bySource(3, 42, edit.sourceRef())).thenReturn(receipt);
        when(mapper.appendEvent(eq(3L), any())).thenAnswer(call -> {
            Event event = call.getArgument(1);
            assertEquals(11L, event.recordId);
            assertEquals("REPLAY", event.kind);
            event.id = 20L;
            return 1;
        });
        assertEquals("11", service.save(command(INITIAL.replace("e1", "e3"))).id());
        error(409, () -> service.save(command(INITIAL.replace("e1", "e4").replace("5", "7"))));
        error(409, () -> service.save(command(CHANGE)));
    }

    @Test
    void correctionThenLateRegradeOfInitialDoesNotDisplaceCorrection() {
        Response initial = response(12, 1, 1, 1);
        Response corrected = response(14, 2, 2, 1);
        var timeline = new GradingTimeline(List.of(initial), List.of(FIRST));
        var correction = timeline.revise(command(CHANGE)).get(0);
        assertEquals(2, correction.attempt());
        assertEquals(12L, correction.correctionOfId());
        assertNull(correction.supersedesId());
        error(400, () -> timeline.revise(command(CHANGE.replace("10:00", "08:00"))));
        error(400, () -> timeline.revise(command(CHANGE.replace("CORRECTION", "REGRADE"))));
        var after = new GradingTimeline(List.of(initial, corrected), List.of(FIRST));
        error(409, () -> after.revise(command(CHANGE)));
        var late = command(CHANGE.replace("CORRECTION", "REGRADE").replace("\"6\"", "\"5\""));
        var regrade = after.revise(late).get(0);
        assertEquals(1, regrade.attempt());
        assertEquals(2, regrade.revision());
        assertEquals(TIME, regrade.submittedAt());
        assertEquals(12L, regrade.supersedesId());
        var finalState = new GradingTimeline(List.of(initial, corrected, response(16, 3, 1, 2)), List.of(FIRST));
        assertEquals("14", finalState.current().get(0).id());
        assertEquals(3, finalState.history().size());
        assertFalse(finalState.history().get(0).latestRevision());
        assertTrue(finalState.history().get(2).latestRevision());
        assertFalse(finalState.history().get(2).current());
        error(409, () -> finalState.revise(late));
    }

    @Test
    void validatesScoreRangesStableIdentityAndVersionZeroWithDuplicateSlots() {
        login(3);
        error(400, () -> command(INITIAL.replace("WRONG", "PENDING")));
        error(400, () -> command(INITIAL.replace("WRONG", "CORRECT")));
        error(400, () -> command(INITIAL.replace("\"maxScore\":2", "\"maxScore\":2.123")));
        String batch = """
                {"eventKey":"a","studentId":"42","action":"INITIAL","subject":"MATH","title":"同题多位",
                 "materialId":"99","materialStructureVersion":1,"submittedAt":"2026-12-20T09:30",
                 "items":[{"positionKey":"s1","unitKey":"a","questionId":"46","questionRowVersion":"0",
                 "selectedOptions":["A","C","A"],"judgement":"CORRECT"},
                 {"positionKey":"s2","unitKey":"b","questionId":"46","questionRowVersion":"0","judgement":"WRONG"}]}
                """;
        Edit edit = command(batch);
        assertNotEquals(GradingRules.fingerprint(edit), GradingRules.fingerprint(command(INITIAL)));
        error(400, () -> command(batch.replace("s2", "s1").replace("\"b\"", "\"a\"")));
        when(compositions.version(99, 1)).thenReturn("""
                {"status":"FINALIZED","slots":[{"slotId":"s1","questionId":"46"},{"slotId":"s2","questionId":"46"}]}
                """);
        when(reviews.approvalJson()).thenReturn("[]");
        error(404, () -> bindings.initial(edit));
        var question = new Question(46, 0, "MATH", """
                {"stemHash":"sample","items":["a"],"options":["A","C"]}
                """);
        when(mapper.publicQuestions(List.of(46L), "[]")).thenReturn(List.of(question));
        var rows = bindings.initial(edit);
        assertEquals("MATCHED", rows.get(0).bindingState());
        assertEquals(List.of("A", "C"), rows.get(0).answer().selectedOptions());
        assertEquals("PENDING", rows.get(1).bindingState());
        error(409, () -> bindings.initial(command(batch.replace("\"0\"", "\"1\""))));
        error(400, () -> bindings.initial(command(batch.replace("s2", "s3"))));
    }

    @Test
    void rollbackSignalOnConcurrentRevisionAndMissingInsertedResponse() {
        owned(1);
        Edit correction = command(CHANGE);
        error(409, () -> service.save(correction));
        verify(mapper, never()).appendEvent(anyLong(), any());
        when(mapper.advance(3, 42, 11, 1)).thenReturn(1);
        when(mapper.appendEvent(eq(3L), any())).thenAnswer(call -> {
            Event event = call.getArgument(1);
            event.id = 13L;
            return 1;
        });
        when(mapper.appendResponses(eq(3L), eq(11L), eq(2), any(), anyList())).thenReturn(1);
        error(409, () -> service.save(correction));
        verify(mapper, never()).appendChildren(eq(3L), eq(42L), eq(11L), eq(2), anyList());
    }

    @Test
    void mapperBindsCurrentStudentAndHistoricalCutoffWithoutAnUnscopedQuery() throws IOException {
        var config = new Configuration();
        for (String name : List.of("KbReviewMapper", "TeacherGradingMapper")) {
            String path = "/mapper/knowledge/" + name + ".xml";
            try (var input = getClass().getResourceAsStream(path)) {
                new XMLMapperBuilder(input, config, path, config.getSqlFragments()).parse();
            }
        }
        String ns = TeacherGradingMapper.class.getName() + ".";
        var summary = config.getMappedStatement(ns + "summary", false).getBoundSql(Map.of("owner", 3L, "student", 42L));
        assertEquals(2, summary.getParameterMappings().size());
        var totals = config.getMappedStatement(ns + "totals", false)
                .getBoundSql(Map.of("owner", 3L, "ids", List.of(11L, 22L), "version", 1));
        assertEquals(5, totals.getParameterMappings().size());
        assertTrue(totals.getSql().contains("n.version_no"));
        var query = config.getMappedStatement(ns + "publicQuestions", false)
                .getBoundSql(Map.of("ids", List.of(46L), "approvalJson", "[]"));
        assertTrue(query.getSql().contains("kb_question.status='READY'"));
        assertTrue(query.getSql().contains("a.row_version=kb_question.row_version"));
    }

    @Test
    void requiresVerifiedTaskAndRejectsSpoofedSourcesBeforeAccessingReceipts() {
        owned(1);
        String hash = "a".repeat(64);
        String body = INITIAL.replace("\"sourceRef\":\"reviewed-grading-1\"", """
                "sourceTaskId":"t1","sourceResultId":"r1","sourceResultVersion":2,"sourceManifestHash":"%s"
                """.formatted(hash));
        Edit raw = JSON.readValue(body, Edit.class);
        Edit normalized = GradingRules.normalize(raw);
        String source = "tc:t1:r1:2:" + hash;
        assertEquals(source, normalized.sourceRef());
        assertEquals(new GradingSourceRef("t1", "r1", 2, hash), GradingSourceRef.parse(source));
        error(400, () -> command(INITIAL.replace("reviewed-grading-1", source)));
        error(400, () -> command(body.replace(hash, "invalid")));
        error(400, () -> command(body.replace("\"sourceTaskId\":\"t1\",", "")));
        doThrow(new ServiceException("任务不存在", 404)).when(sources).requireConfirmed("t1", "r1", 2, hash);
        error(404, () -> service.save(raw));
        verify(mapper, never()).byEvent(3, "e1");
        verify(mapper, never()).appendEvent(anyLong(), any());
    }

    @Test
    void initialSourceRetryRevalidatesAndReturnsFrozenSourceMetadata() {
        owned(1);
        String hash = "b".repeat(64);
        String body = INITIAL.replace("\"sourceRef\":\"reviewed-grading-1\"", """
                "sourceTaskId":"t2","sourceResultId":"r2","sourceResultVersion":1,"sourceManifestHash":"%s"
                """.formatted(hash));
        Edit raw = JSON.readValue(body, Edit.class);
        Edit normalized = GradingRules.normalize(raw);
        when(mapper.byEvent(3, "e1")).thenReturn(new Receipt(11, 1, GradingRules.fingerprint(normalized)));
        when(mapper.header(3, 11)).thenReturn(new Header(11, 42, "学生", "周练", "MATH",
                TIME, normalized.sourceRef(), null, null, 1));
        var record = service.save(raw);
        verify(sources).requireConfirmed("t2", "r2", 1, hash);
        assertEquals("t2", record.sourceTaskId());
        assertEquals("r2", record.sourceResultId());
        assertEquals(1, record.sourceResultVersion());
        assertEquals(hash, record.sourceManifestHash());
        assertEquals(normalized.sourceRef(), record.sourceRef());
    }

    @Test
    void rejectsFractionalOrCoercedVersions() {
        for (String field : List.of("expectedVersion", "materialStructureVersion", "sourceResultVersion")) {
            for (String value : List.of("1.5", "1.0", "1e0", "\"1\"", "true", "2147483648")) {
                String body = "{\"" + field + "\":" + value + "}";
                assertThrows(JacksonException.class, () -> JSON.readValue(body, Edit.class));
            }
        }
        assertEquals(1, command(CHANGE).expectedVersion());
    }

    @Test
    void correctionRechecksFrozenOptionsInBothDirectionsEvenAfterAnEarlierCorrection() {
        String evidence = """
                {"stemHash":"original","options":["A","B"]}
                """;
        var first = new Response(12, 1, 1, 1, 1, "INITIAL", TIME, "1", null, "46", "0",
                "MATCHED", "ANSWERED", "CORRECT", BigDecimal.valueOf(2), BigDecimal.valueOf(2), null, null, TIME, evidence);
        var choice = new Child(12, "SELECTED_OPTION", "A", 1, "A");
        var initial = new GradingTimeline(List.of(first), List.of(choice));
        String update = CHANGE.replace("\"answer\":\"6\"", """
                "questionId":"46","questionRowVersion":"0","selectedOptions":["Z"]
                """);
        assertEquals("PENDING", initial.revise(command(update)).get(0).bindingState());
        var pending = new Response(14, 1, 2, 2, 1, "CORRECTION", TIME, "1", null, "46", "0",
                "PENDING", "ANSWERED", "CORRECT", BigDecimal.valueOf(2), BigDecimal.valueOf(2), null, "12", TIME, null);
        var after = new GradingTimeline(List.of(first, pending), List.of(choice,
                new Child(14, "SELECTED_OPTION", "Z", 1, "Z")));
        Edit fixed = command(update.replace("\"12\"", "\"14\"").replace("\"Z\"", "\"B\""));
        assertEquals("MATCHED", after.revise(fixed).get(0).bindingState());
        assertEquals("PENDING", new GradingTimeline(List.of(pending), List.of())
                .revise(fixed).get(0).bindingState());
        verifyNoInteractions(mapper, reviews, compositions);
    }

    private void owned(int version) {
        login(3);
        when(mapper.lockOwner(3)).thenReturn(3L);
        when(students.lock(3, 42)).thenReturn(new Row(42, 0, "学生", 7, 2026, "MATH",
                null, null, null, null, false, null, null));
        when(mapper.header(3, 11)).thenReturn(new Header(11, 42, "学生", "周练", "MATH",
                TIME, "reviewed-grading-1", null, null, version));
        when(mapper.responses(3, 11, 1)).thenReturn(List.of(response(12, 1, 1, 1)));
        when(mapper.children(3, 11, 1)).thenReturn(List.of(FIRST));
        when(mapper.totals(3, List.of(11L), 1)).thenReturn(List.of(
                new Stats(11, 1, 1, 0, 1, 0, 0, BigDecimal.ZERO, BigDecimal.valueOf(2))));
    }

    private static Response response(long id, int version, int attempt, int revision) {
        return new Response(id, 1, version, attempt, revision,
                attempt > 1 ? "CORRECTION" : revision > 1 ? "REGRADE" : "INITIAL",
                TIME, "1", null, null, null, "MANUAL", "ANSWERED", "WRONG",
                BigDecimal.ZERO, BigDecimal.valueOf(2), null, null, TIME, null);
    }

    private static Edit command(String json) {
        return GradingRules.normalize(JSON.readValue(json, Edit.class));
    }

    private static void login(long owner) {
        var user = new SysUser(owner);
        var principal = new LoginUser(owner, null, user, Set.of("*:*:*"));
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, List.of()));
    }

    private static void error(int code, Runnable operation) {
        assertEquals(code, assertThrows(ServiceException.class, operation::run).getCode());
    }
}
