package com.ruoyi.knowledge.personalquestion;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.ruoyi.common.core.domain.entity.SysUser;
import com.ruoyi.common.core.domain.model.LoginUser;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.html.KbHtmlCodec;
import com.ruoyi.knowledge.importing.QuestionSharedContentService;
import com.ruoyi.knowledge.importing.mapper.QuestionV2Mapper;
import com.ruoyi.knowledge.mapper.PersonalQuestionMapper;
import com.ruoyi.knowledge.personalquestion.PersonalQuestionModels.CopyRow;
import com.ruoyi.knowledge.personalquestion.PersonalQuestionModels.Intake;
import com.ruoyi.knowledge.personalquestion.PersonalQuestionModels.Origin;
import com.ruoyi.knowledge.personalquestion.PersonalQuestionModels.SnapshotRow;
import com.ruoyi.knowledge.review.KbReviewService;
import com.ruoyi.knowledge.service.IKbQuestionService;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class PersonalQuestionIntakeTest {
    private final PersonalQuestionMapper mapper = mock(PersonalQuestionMapper.class);
    private final IKbQuestionService questions = mock(IKbQuestionService.class);
    private final KbReviewService reviews = mock(KbReviewService.class);
    private final QuestionSharedContentService shared = mock(QuestionSharedContentService.class);
    private final PersonalQuestionService service = new PersonalQuestionService(mapper, questions, reviews,
            new KbHtmlCodec(), shared, mock(QuestionV2Mapper.class));

    private static final String KEY = "feishu:test:1";
    private static final String STEM = "<p>求 5+8 的值。</p>";

    private static void login(long owner) {
        SysUser user = new SysUser(owner);
        user.setUserName(owner == 132 ? "yumi-materials" : "teacher-" + owner);
        LoginUser login = new LoginUser(owner, null, user, Set.of("knowledge:question:list", "knowledge:question:query"));
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(login, null, List.of()));
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        verifyNoInteractions(questions, reviews);
    }

    private static Intake input(String key, String stem) {
        return new Intake(key, "source:" + key, "练习", "MATH", "FILL", stem, null, null);
    }

    private static CopyRow copy(Long revision) {
        return new CopyRow(41, null, 0, "练习", "MATH", "FILL", STEM, null, null,
                LocalDateTime.now(), LocalDateTime.now(), revision, false, false);
    }

    private static void error(int code, Runnable call) {
        assertEquals(code, assertThrows(ServiceException.class, call::run).getCode());
    }

    @Test
    void privateIntakeWritesOneRevisionAndReusesItForOtherSources() {
        login(7);
        var stored = new AtomicReference<SnapshotRow>();
        var origin = new java.util.HashMap<String, Origin>();
        when(mapper.intakeOrigin(eq(7L), anyString())).thenAnswer(i -> origin.get(i.getArgument(1, String.class)));
        doAnswer(i -> {
            Origin row = i.getArgument(1);
            origin.putIfAbsent(row.sourceKey(), row);
            return null;
        }).when(mapper).bindOrigin(eq(7L), any());
        when(mapper.lockDirect(eq(7L), anyString())).thenReturn(copy(null), copy(70L));
        when(mapper.lockCopy(7L, 41L)).thenReturn(copy(70L));
        when(mapper.copy(7L, 41L)).thenReturn(copy(70L));
        when(mapper.copySnapshot(7L, 41L)).thenAnswer(i -> stored.get());
        when(shared.savePersonal(eq(41L), eq(0L), any(), anyString(), eq(List.of()), eq("teacher-7"))).thenAnswer(i -> {
            ObjectNode snapshot = i.getArgument(2);
            assertFalse(snapshot.has("status"));
            stored.set(new SnapshotRow(70L, snapshot.toString()));
            return 70L;
        });
        var first = service.intake(input(KEY, STEM));
        assertNull(first.sourceQuestionId());
        assertEquals("41", first.id());
        assertEquals("70", first.contentRevisionId());
        assertEquals("0", first.rowVersion());
        assertEquals(first.id(), service.intake(input(KEY, STEM)).id());
        assertEquals(first.id(), service.intakeByKey(KEY).id());
        var second = service.intake(input("other", STEM));
        assertEquals(first.id(), second.id());
        assertEquals("other", second.questionV2().at("/sourceSnapshot/sourceKey").asString());
        assertEquals(KEY, service.intakeByKey(KEY).questionV2().at("/sourceSnapshot/sourceKey").asString());
        error(409, () -> service.intake(input(KEY, "<p>变更</p>")));
        verify(shared, times(1)).savePersonal(anyLong(), anyLong(), any(), anyString(), anyList(), anyString());
        login(8);
        error(404, () -> service.intakeByKey(KEY));
        error(404, () -> service.get(41));
        verify(mapper).intakeOrigin(8L, KEY);
        verify(mapper).copy(8L, 41L);
    }

    @Test
    void rejectAdminAndSharedAccountBeforeLookup() {
        for (long owner : List.of(1L, 132L)) {
            login(owner);
            error(403, () -> service.intake(input(KEY, STEM)));
            error(403, () -> service.intakeByKey(KEY));
        }
        verifyNoInteractions(mapper, shared);
    }

    @Test
    void deletionTombstoneDoesNotRecreateTheQuestion() {
        login(8L);
        when(mapper.intakeOrigin(8L, KEY)).thenReturn(new Origin(KEY, "source", "hash", null, 0, 12));
        error(404, () -> service.intake(input(KEY, STEM)));
        error(404, () -> service.intakeByKey(KEY));
        verify(mapper, never()).insertDirect(anyLong(), any(), any(), any(), any());
        verifyNoInteractions(shared);
    }

    @Test
    void acceptsOnlyDecodableInlinePngOrJpegAndStripsActiveContent() throws Exception {
        for (String media : List.of("png", "jpeg")) {
            var buffer = new ByteArrayOutputStream();
            assertTrue(ImageIO.write(new BufferedImage(12, 12, BufferedImage.TYPE_INT_RGB), media, buffer));
            String data = "data:image/" + media + ";base64," + Base64.getEncoder().encodeToString(buffer.toByteArray());
            var html = new PersonalIntakeContent(new KbHtmlCodec()).prepare("图题",
                    "<p>题目<img onerror='alert(1)' src='" + data + "'></p><script>alert(1)</script>", null, null);
            assertTrue(html.stemHtml().contains(data));
            assertFalse(html.stemHtml().contains("alert"));
            assertFalse(html.stemHtml().contains("kb-asset"));
        }
        for (String bad : List.of("javascript:x", "https://example.org/a.jpg", "data:image/jpeg;base64,YmFk",
                "data:image/svg+xml;base64,PHN2Zy8+", "kb-asset:5", "file:///a")) {
            error(400, () -> new PersonalIntakeContent(new KbHtmlCodec())
                    .prepare("图题", "<img src='" + bad + "'>", null, null));
        }
    }

    @Test
    void compositePartsAndOptionsPersistAsStructuredContent() {
        String stem = "<p>共用题干</p><div data-kb-role='group' data-columns='1'>"
                + "<div data-item-key='a'>第一问</div><div data-item-key='b'>第二问</div></div>";
        String answer = stem.replace("共用题干", "").replace("第一问", "甲").replace("第二问", "乙");
        var clean = new PersonalIntakeContent(new KbHtmlCodec()).prepare("题", stem, answer, null);
        var snapshot = PersonalQuestionSnapshot.intake(input(KEY, stem), clean);
        assertEquals("乙", snapshot.at("/items/1/answerHtml").asString());
        assertEquals("a", snapshot.at("/items/0/key").asString());
        String choice = "<p>选一项</p><div data-kb-role='options'>"
                + "<div data-option-key='A'>苹果</div><div data-option-key='B'>梨</div></div>";
        var options = PersonalQuestionSnapshot.intake(input(KEY, choice),
                new PersonalIntakeContent(new KbHtmlCodec()).prepare("题", choice, null, null));
        assertEquals("苹果", options.at("/options/0/text").asString());
    }

    @Test
    void rejectCallerSuppliedOwnershipOrReviewFields() {
        var json = JsonMapper.builder().build();
        ObjectNode record = json.valueToTree(input(KEY, STEM));
        for (String field : List.of("ownerId", "status", "sourceQuestionId")) {
            ObjectNode spoofed = record.deepCopy().put(field, "1");
            assertThrows(RuntimeException.class, () -> json.treeToValue(spoofed, Intake.class));
        }
    }
}
