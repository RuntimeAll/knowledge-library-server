package com.ruoyi.knowledge.personalquestion;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.ruoyi.common.core.domain.entity.SysUser;
import com.ruoyi.common.core.domain.model.LoginUser;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.importing.QuestionSharedContentService;
import com.ruoyi.knowledge.mapper.PersonalQuestionMapper;
import com.ruoyi.knowledge.personalquestion.PersonalQuestionModels.Content;
import com.ruoyi.knowledge.personalquestion.PersonalQuestionModels.CopyRow;
import com.ruoyi.knowledge.personalquestion.PersonalQuestionModels.Intake;
import com.ruoyi.knowledge.personalquestion.PersonalQuestionModels.Origin;
import com.ruoyi.knowledge.personalquestion.PersonalQuestionModels.SnapshotRow;
import com.ruoyi.knowledge.personalquestion.PersonalTeachingRepository.Target;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class PersonalTeachingServiceTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Target TARGET = new Target(17, "求和", 2, 18, "加法", 3, 19,
            "教材", 1, 44, "MATH_SUM", "加法", 1);
    private static final String EVIDENCE = "growth:v1:" + "a".repeat(64);
    private static final String REVIEW = "growth:v1:" + "b".repeat(64);
    private static final String STEM = "<p>2+3</p>";
    private static final String ANSWER = "<p>5</p>";
    private static final String ANALYSIS = "<p>2 加 3 等于 5</p>";
    private final PersonalQuestionMapper mapper = mock(PersonalQuestionMapper.class);
    private final QuestionSharedContentService history = mock(QuestionSharedContentService.class);
    private final PersonalTeachingRepository ledger = mock(PersonalTeachingRepository.class);
    private final PersonalTeachingService service = new PersonalTeachingService(mapper, history, ledger);
    private ObjectNode stored;
    private boolean saved;
    private boolean answered = true;
    private List<String> verified = List.of();

    private static ObjectNode permit() {
        return JSON.createObjectNode().put("ownerId","7").put("questionId","41")
                .put("rowVersion","0").put("contentRevisionId","70")
                .put("kpId","17").put("kpVersion","2").put("nodeId","18").put("nodeVersion","3")
                .put("outlineId","19").put("outlineVersion","1").put("methodId","44")
                .put("methodCode","MATH_SUM").put("definitionVersion","1")
                .put("solutionVerified",true).put("evidenceRef",EVIDENCE).put("reviewRef",REVIEW);
    }

    private CopyRow copy() {
        return new CopyRow(41, null, saved ? 1 : 0, "练习", "MATH", "FILL", STEM,
                answered ? ANSWER : null, answered ? ANALYSIS : null,
                null, null, saved ? 71L : 70L, saved, saved);
    }

    private static void login(long id) {
        SysUser user = new SysUser(id);
        user.setUserName("t" + id);
        var login = new LoginUser(id, null, user, Set.of("knowledge:question:list","knowledge:question:query"));
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(login, null, List.of()));
    }

    @BeforeEach
    void givenOriginal() {
        login(7);
        stored = PersonalQuestionSnapshot.intake(new Intake("source-A", "{}", "练习", "MATH", "FILL", STEM,
                ANSWER, ANALYSIS), new Content("练习", STEM, "2+3", ANSWER, ANALYSIS));
        stored.withObjectProperty("sourceSnapshot").putObject("personalParent").put("id","23").put("rowVersion","0");
        when(mapper.intakeOrigin(7, "source-A")).thenReturn(new Origin("source-A", "{}", "h", 41L, 0, 70L));
        when(mapper.lockCopy(7, 41)).thenAnswer(i -> copy());
        when(mapper.copy(7, 41)).thenAnswer(i -> copy());
        when(mapper.copySnapshot(7, 41)).thenAnswer(i -> new SnapshotRow(saved ? 71 : 70, stored.toString()));
        when(mapper.touchCopy(7, 41, 0)).thenReturn(1);
        when(history.savePersonal(eq(41L), eq(1L), any(), anyString(), eq(List.of()), eq("t7"))).thenAnswer(i -> {
            stored = i.getArgument(2);
            saved = true;
            return 71L;
        });
        when(ledger.confirm(eq("MATH"), any())).thenReturn(TARGET);
        when(ledger.current(eq(7L), any())).thenAnswer(i -> saved ? TARGET : null);
        doAnswer(i -> { verified = List.of(""); return null; }).when(ledger).record(eq(71L), any(), anyList());
        when(ledger.verifiedParts(71L, TARGET, EVIDENCE, REVIEW)).thenAnswer(i -> verified);
    }

    @AfterEach
    void clear() { SecurityContextHolder.clearContext(); }

    @Test
    void reviewedLinksAreVersionedReadableAndReplayable() {
        assertFalse(service.inspect(41).linked());
        var result = service.apply(41, permit());
        assertTrue(result.linked());
        assertTrue(result.solutionVerified());
        assertEquals("71", result.contentRevisionId());
        assertEquals("1", result.rowVersion());
        assertEquals("17", stored.at("/metadata/primaryKpId").asString());
        assertEquals("18", stored.at("/metadata/chapterRefs/0/nodeId").asString());
        assertEquals("MATH_SUM", stored.at("/metadata/methods/0/methodCode").asString());
        assertEquals("23", stored.at("/sourceSnapshot/personalParent/id").asString());
        assertEquals("source-A", stored.at("/sourceSnapshot/sourceKey").asString());
        assertEquals(result, service.apply(41, permit()));
        assertEquals(result, service.inspect(41));
        verify(mapper, times(1)).touchCopy(anyLong(), anyLong(), anyLong());
        verify(ledger, times(1)).record(eq(71L), any(),
                eq(List.of(new PersonalTeachingRecord.Body("", "5", "2 加 3 等于 5"))));
    }

    @Test
    void incompleteOrUnreviewedAnswersNeverBecomeVerified() {
        answered = false;
        var result = service.apply(41, permit());
        assertTrue(result.linked());
        assertFalse(result.solutionVerified());
        verify(ledger, never()).record(anyLong(), any(), anyList());
    }

    @Test
    void allowSubsequentEnrichmentWithoutPromotingAFlagAlone() {
        assertFalse(service.apply(41, permit().put("solutionVerified", false)).solutionVerified());
        verify(ledger, never()).record(anyLong(), any(), anyList());
    }

    @Test
    void deniesCrossOwnerCrossIdStaleOrInvalidPermit() {
        error(403, () -> service.apply(42, permit()));
        error(409, () -> service.apply(41, permit().put("contentRevisionId","100")));
        error(409, () -> service.apply(41, permit().put("rowVersion","1")));
        error(400, () -> service.apply(41, permit().put("kpVersion", 2)));
        error(400, () -> service.apply(41, permit().put("reviewRef", EVIDENCE)));
        login(8);
        error(403, () -> service.apply(41, permit()));
        error(404, () -> service.inspect(41));
        login(1);
        error(403, () -> service.inspect(41));
        verifyNoInteractions(history);
    }

    @Test
    void requireActiveSourceSameSubjectAndExactDefinition() {
        assertTrue(TARGET.matches(PersonalTeachingRecord.parse(permit())));
        for (String key : List.of("kpVersion","outlineVersion","nodeVersion","definitionVersion","methodId")) {
            assertFalse(TARGET.matches(PersonalTeachingRecord.parse(permit().put(key,"11"))));
        }
        stored.withObjectProperty("sourceSnapshot").put("sourceKey","orphan");
        error(409, () -> service.apply(41, permit()));
        verifyNoInteractions(history);
    }

    @Test
    void manualRelationshipsCannotBeOverwritten() {
        var meta = stored.withObjectProperty("metadata");
        meta.putArray("kpIds").add("99");
        meta.put("primaryKpId","99");
        error(409, () -> service.apply(41, permit()));
        verifyNoInteractions(history);
    }

    @Test
    void editsInvalidateOnlyTheAutomaticLinks() {
        var meta = stored.withObjectProperty("metadata");
        meta.putArray("kpIds").add("17");
        meta.put("primaryKpId","17");
        service.apply(41, permit());
        PersonalQuestionSnapshot.update(stored, copy(), new Content("练习","<p>2×4</p>","2×4",null,null));
        assertEquals("17",stored.at("/metadata/primaryKpId").asString());
        assertTrue(stored.at("/metadata/methods").isMissingNode());
        assertTrue(stored.at("/metadata/chapterRefs").isEmpty());
        assertTrue(PersonalTeachingRecord.stamp(stored).isMissingNode());
    }

    @Test
    void rejectPartialGroupForSolutionLedger() {
        var parts = stored.putArray("items");
        parts.addObject().put("key","a").put("answerHtml","5").put("analysisHtml","2+3");
        parts.addObject().put("key","b").put("answerHtml","4");
        assertTrue(PersonalTeachingRecord.answers(copy(),stored).isEmpty());
        ((ObjectNode) parts.get(1)).put("analysisHtml","2+2");
        assertEquals(2, PersonalTeachingRecord.answers(copy(),stored).size());
    }

    private static void error(int code, Runnable call) {
        assertEquals(code, assertThrows(ServiceException.class, call::run).getCode());
    }
}
