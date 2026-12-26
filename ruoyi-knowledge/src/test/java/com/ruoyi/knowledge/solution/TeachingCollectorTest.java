package com.ruoyi.knowledge.solution;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.review.TeachingAuthorizations;
import com.ruoyi.knowledge.search.TeachingProjection;
import com.ruoyi.knowledge.search.TeachingProjection.Part;
import com.ruoyi.knowledge.solution.SolutionContract.Method;
import com.ruoyi.knowledge.solution.SolutionContract.Review;
import com.ruoyi.knowledge.solution.SolutionContract.Save;
import com.ruoyi.knowledge.solution.SolutionLedger.Entry;
import com.ruoyi.knowledge.solution.SolutionLedger.Evidence;
import com.ruoyi.knowledge.solution.SolutionLedger.Stamp;
import com.ruoyi.knowledge.solution.TeachingReceipt.Request;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class TeachingCollectorTest {
    private static final String HASH = "a".repeat(64);
    private static final String STEM = "第一小组有5名同学，他们的平均分是92分。后来小明加入了这个小组，"
            + "现在的平均分比原来提高了0.5分。小明得了多少分？";
    private static final String WORK = """
            "method":"总分差法","answer":"95","unit":"分","uncertainty":"","status":"VERIFIED",
            "steps":["92×5=460","92.5×6=555","555−460=95"]
            """;
    private static final String ROW = """
            {"metadata":{"subject":"MATH","unitKind":"SINGLE","contentKind":"EXERCISE"},
            "status":"VERIFIED","answerStatus":"VERIFIED","errors":[],"partKeys":["root"],
            "parts":[{"key":"root","answerStatus":"VERIFIED",%s,"verification":{%s}}]}
            """.formatted(WORK, WORK);
    private static final String RAW = """
            {"schemaVersion":"question-solution/v1","questions":[{"questionId":"8","rowVersion":"0",
            "contentRevisionId":"9","contentHash":"%s",%s]}
            """.formatted(HASH, ROW.substring(1));
    private static final String CHECK = """
            {"kind":"INDEPENDENT_COMPARISON","partKeys":["root"],
             "parts":[{"key":"root","verdict":"MATCH","reason":"核对原答与验算"}]}
            """;
    private final TeachingAuthorizations auth = mock(TeachingAuthorizations.class);
    private final TeachingProjection projection = mock(TeachingProjection.class);
    private final TeachingDefinitionStore defs = mock(TeachingDefinitionStore.class);
    private final SolutionLedger ledger = mock(SolutionLedger.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
    private final TeachingCollector service = new TeachingCollector(auth, projection, defs, ledger, events, manager);
    private static final Part PART = new Part("", STEM, List.of());
    private Entry last;

    private static String base(String value) {
        return Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private static Request ready(boolean preview) {
        return new Request("8", "1", "9", HASH, base(RAW), base(CHECK), preview);
    }

    @BeforeEach void fixture() {
        var owner = new TeachingAuthorizations.Operator(7, "test");
        when(auth.operator()).thenReturn(owner);
        when(auth.confirm(owner, 8, "1", "9", HASH, TeachingReceipt.digest(TeachingReceipt.decode(base(RAW)))))
                .thenReturn("0");
        when(manager.getTransaction(any())).thenAnswer(i -> new SimpleTransactionStatus());
        when(ledger.scope(any(), eq(true))).thenReturn(new SolutionLedger.Scope("MATH", "READY"));
        when(projection.parts(any(), anyBoolean(), eq("test"))).thenReturn(List.of(PART));
        when(defs.resolve(any(),eq("test"),any(),anyBoolean())).thenReturn(new TeachingDefinitionStore.Target("4", 1));
        when(ledger.latest(any(), eq("MATH"))).thenAnswer(i -> last == null ? List.of() : List.of(last));
        when(ledger.insert(any(), any())).thenAnswer(i -> {
            Save save = i.getArgument(0);
            List<Method> methods = save.methods().stream().map(m -> new Method(1, m.methodId(),
                    m.definitionVersion(), "总量差法", m.role(), m.stepRef())).toList();
            last = new Entry(14, "", save.solutionKey(), save.expectedSolutionVersion() + 1, save.steps(),
                    save.conclusion(), "test", "PENDING", new Evidence(save.evidenceRef(), "7", save.pin(),
                    save.gaps()), null, methods);
            return last.id();
        });
        doAnswer(i -> {
            Review review = i.getArgument(1);
            var stamp = new Stamp(review.reviewRef(), TeachingDefinitionStore.SYSTEM, "VERIFIED", "", null);
            last = new Entry(last.id(), "", last.key(), last.version(), last.steps(), last.conclusion(), "test",
                    "VERIFIED", last.evidence(), stamp, last.methods());
            return null;
        }).when(ledger).certify(any(), any());
    }

    @Test void exactStepBoundAndReviewCanBeReplayedWithoutSecondWrite() {
        var first = service.collect(ready(false)).items().get(0);
        assertFalse(first.reused());
        assertEquals("VERIFIED", first.status());
        assertEquals("s3", first.stepRef());
        assertEquals("MATH_TOTAL_DIFF", first.methodCode());
        assertEquals("14", first.solutionId());
        assertEquals("7", last.evidence().actorId());
        assertEquals(TeachingDefinitionStore.SYSTEM, last.stamp().actorId());
        assertTrue(service.collect(ready(false)).items().get(0).reused());
        verify(ledger).insert(any(), any());
        verify(ledger).certify(any(), any());
    }

    @Test void previewAndMismatchNeverWrite() {
        var result = service.collect(ready(true));
        assertEquals("PREVIEW", result.status());
        assertEquals("", result.items().get(0).solutionId());
        var veto = new Request("8", "1", "9", HASH, base(RAW), base(CHECK.replace("MATCH", "MISMATCH")), false);
        assertThrows(ServiceException.class, () -> service.collect(veto));
        verify(ledger, never()).insert(any(), any());
        verify(defs, never()).aliases(any(), any(), any(), any(), any());
        verifyNoInteractions(events);
        verify(manager).rollback(any());
    }

    @Test void originalDraftProofIsMandatoryAndApprovalIsNotGrantedByMethodLink() {
        var draft = new Request("8", "0", "9", HASH, base(ROW), "", false);
        when(ledger.scope(any(), eq(true))).thenReturn(new SolutionLedger.Scope("MATH", "DRAFT"));
        assertThrows(ServiceException.class, () -> service.collect(draft));
        verifyNoInteractions(defs);
        var proof = TeachingReceipt.parse(draft, false, TeachingReceipt.decode(draft.solutionJson()), "", "MATH");
        var input = TeachingReceipt.inputs(proof, draft, List.of(PART)).get(0);
        last = new Entry(13, "", "dual-" + proof.digest().substring(0, 40), 1, input.steps(), input.conclusion(),
                "test", "PENDING", new Evidence("dual:" + proof.digest() + ":4:1", "7", input.pin(),
                List.of("METHOD_UNPROVEN")), null, List.of());
        var item = service.collect(draft).items().get(0);
        assertEquals("PENDING", item.status());
        assertEquals("DRAFT", item.reason());
        assertEquals("MATH_TOTAL_DIFF", item.methodCode());
        assertEquals(2, last.version());
        assertTrue(service.collect(draft).items().get(0).reused());
        verify(ledger, never()).certify(any(), any());
        verifyNoInteractions(events);
        when(ledger.scope(any(), eq(true))).thenReturn(new SolutionLedger.Scope("MATH", "READY"));
        assertEquals("VERIFIED", service.collect(ready(false)).items().get(0).status());
        assertEquals(3, last.version());
        assertTrue(service.collect(ready(false)).items().get(0).reused());
    }

    @Test void unrecognizedMethodDoesNotBecomeAnApprovedPath() {
        when(projection.parts(any(), anyBoolean(), eq("test"))).thenReturn(List.of(new Part("", "无关", List.of())));
        var item = service.collect(ready(false)).items().get(0);
        assertEquals("PENDING", item.status());
        assertEquals("", item.methodCode());
        assertEquals("METHOD_UNPROVEN", item.reason());
        verifyNoInteractions(defs);
        verify(ledger, never()).certify(any(), any());
    }

    @Test void invalidEncodingDuplicateJsonAndMixedPartsAreRejected() {
        assertThrows(ServiceException.class, () -> TeachingReceipt.decode("YQ"));
        assertThrows(ServiceException.class, () -> TeachingReceipt.decode("!"));
        byte[] raw = "{\"a\":1,\"a\":2}".getBytes(StandardCharsets.UTF_8);
        assertThrows(ServiceException.class, () -> TeachingReceipt.parse(ready(false), true, raw, "0", "MATH"));
        when(projection.parts(any(), anyBoolean(), eq("test"))).thenReturn(List.of(new Part("x", STEM, List.of())));
        assertThrows(ServiceException.class, () -> service.collect(ready(false)));
        verifyNoInteractions(defs);
        verify(ledger, never()).insert(any(), any());
    }
}
