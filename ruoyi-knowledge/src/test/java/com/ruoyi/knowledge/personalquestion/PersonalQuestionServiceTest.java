package com.ruoyi.knowledge.personalquestion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.ruoyi.common.core.domain.entity.SysUser;
import com.ruoyi.common.core.domain.model.LoginUser;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.domain.KbQuestion;
import com.ruoyi.knowledge.html.KbHtmlCodec;
import com.ruoyi.knowledge.importing.QuestionSharedContentService;
import com.ruoyi.knowledge.mapper.PersonalQuestionMapper;
import com.ruoyi.knowledge.personalquestion.PersonalQuestionModels.AssetRef;
import com.ruoyi.knowledge.personalquestion.PersonalQuestionModels.Content;
import com.ruoyi.knowledge.personalquestion.PersonalQuestionModels.CopyRow;
import com.ruoyi.knowledge.personalquestion.PersonalQuestionModels.Edit;
import com.ruoyi.knowledge.personalquestion.PersonalQuestionModels.FavoriteRow;
import com.ruoyi.knowledge.personalquestion.PersonalQuestionModels.SnapshotRow;
import com.ruoyi.knowledge.review.KbReviewService;
import com.ruoyi.knowledge.service.IKbQuestionService;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import org.jsoup.Jsoup;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

class PersonalQuestionServiceTest {
    private final PersonalQuestionMapper mapper = mock(PersonalQuestionMapper.class);
    private final IKbQuestionService questions = mock(IKbQuestionService.class);
    private final KbReviewService reviews = mock(KbReviewService.class);
    private final QuestionSharedContentService shared = mock(QuestionSharedContentService.class);
    private final PersonalQuestionService service = new PersonalQuestionService(mapper, questions, reviews,
            new KbHtmlCodec(), shared, mock(com.ruoyi.knowledge.importing.mapper.QuestionV2Mapper.class));

    @AfterEach
    void clearLogin() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void existingCopySurvivesSourceWithdrawalAndDifferentUsersGetIndependentRows() {
        login(7);
        CopyRow existing = row(33, 71, 1, "<p>老师的版本</p>");
        when(mapper.copyBySource(7, 71)).thenReturn(existing);
        assertEquals("33", service.createCopy(71).id());
        verifyNoInteractions(questions, shared);

        login(9);
        KbQuestion source = new KbQuestion();
        source.setId(71L);
        source.setRowVersion(5L);
        source.setStemHtml("<p>公共题</p>");
        source.setKpIds(List.of(400L));
        source.setV2RecordJson("""
                {"questionId":"71","rowVersion":"5","sourceSnapshot":{"sourceId":"88"},
                 "stem":"公共题","stemHtml":"<p>公共题</p>","metadata":{"kpIds":["400"],"primaryKpId":"400",
                    "methods":[{"name":"相加","role":"MAIN","methodCode":"ADD"}]}}
                """);
        when(mapper.lockPublicVersion(71)).thenReturn(5L);
        source.setAssetIds(List.of(46L, 46L));
        when(questions.list(any())).thenReturn(List.of(source));
        when(questions.get(71L)).thenReturn(source);
        when(mapper.lockCopyBySource(9, 71)).thenReturn(row(34, 71, 0, "<p>公共题</p>"));
        when(mapper.copyAssets(9, List.of(34L))).thenReturn(List.of(new AssetRef(34, 46)));
        var copy = service.createCopy(71);
        assertEquals("34", copy.id());
        assertEquals(List.of("46"), copy.assetIds());
        verify(mapper).insertCopyAssets(34, List.of(46L));
        verify(shared).savePersonal(eq(34L), eq(0L), argThat(record ->
                "34".equals(record.path("questionId").asString()) && !record.has("sourceSnapshot")
                        && "ADD".equals(record.path("metadata").path("methods").get(0).path("methodCode").asString())),
                anyString(), eq(List.of(46L)), eq("personal-test"));
        verify(questions).list(argThat(query -> "NORMAL".equals(query.getPurpose()) && List.of(71L).equals(query.getIds())));
    }

    @Test
    void normalQuestionGateAndOwnerPredicatesHoldForEveryPrivateActionEvenAsAdministrator() {
        login(1);
        when(questions.list(any())).thenReturn(List.of());
        assertStatus(404, () -> service.createCopy(71));
        assertStatus(404, () -> service.favorite(71));
        verify(questions, never()).get(71L);

        assertStatus(404, () -> service.get(33));
        assertStatus(404, () -> service.updateCopy(33, new Edit("0", "标题", "<p>题干</p>", null, null)));
        assertStatus(404, () -> service.deleteCopy(33, "0"));
        assertStatus(404, () -> service.requireCopyAsset(33, 46));
        assertTrue(service.byIds("33").isEmpty());
        assertStatus(400, () -> service.byIds(null));
        assertStatus(400, () -> service.favoriteStatus(null));
        verify(mapper).copy(1, 33);
        verify(mapper).hasCopyAsset(1, 33, 46);
        verify(mapper).copiesByIds(1, List.of(33L));
        verify(mapper, never()).insertFavorite(eq(1L), eq(71L));
    }

    @Test
    void versionAndRetainedAssetValidationRunBeforeWrite() {
        login(7);
        CopyRow old = row(33, 71, 2, "<p>旧题</p>");
        when(mapper.lockCopy(7, 33)).thenReturn(old);
        when(mapper.copyAssets(7, List.of(33L))).thenReturn(List.of(new AssetRef(33, 46)));
        assertStatus(409, () -> service.updateCopy(33, new Edit("1", "旧提交", "<p>旧题</p>", null, null)));
        assertStatus(409, () -> service.deleteCopy(33, "1"));
        assertStatus(400, () -> service.deleteCopy(33, null));
        assertStatus(400, () -> service.updateCopy(33, new Edit("2", "新题", "   ", null, null)));
        assertStatus(400, () -> service.updateCopy(33, new Edit("2", "新题", "<img src='https://example.test/p'>", null, null)));
        assertStatus(400, () -> service.updateCopy(33, new Edit("2", "新题", "<img src='kb-asset:47'>", null, null)));
        verify(mapper, never()).updateCopy(eq(7L), eq(33L), eq(2L), any());
        verify(mapper, never()).deleteCopy(7, 33, 2);

        String edited = "<p>已改题干 <span data-tex='x^2'></span><img src='kb-asset:46' data-asset-id='46' onerror='illegal()'></p>";
        when(mapper.updateCopy(eq(7L), eq(33L), eq(2L), any())).thenReturn(1);
        when(mapper.copy(7, 33)).thenReturn(row(33, 71, 3, edited));
        assertEquals("3", service.updateCopy(33, new Edit("2", " 新题 ", edited, null, null)).rowVersion());
        ArgumentCaptor<Content> saved = ArgumentCaptor.forClass(Content.class);
        verify(mapper).updateCopy(eq(7L), eq(33L), eq(2L), saved.capture());
        assertEquals("新题", saved.getValue().title());
        var parsed = Jsoup.parseBodyFragment(saved.getValue().stemHtml());
        assertEquals("kb-asset:46", parsed.selectFirst("img").attr("src"));
        assertEquals("46", parsed.selectFirst("img").attr("data-asset-id"));
        assertEquals("x^2", parsed.selectFirst("[data-latex]").attr("data-latex"));
        assertFalse(parsed.selectFirst("img").hasAttr("onerror"));
    }

    @Test
    void personalGroupEditKeepsOwnedStructureAndRejectsRenumbering() {
        login(7);
        String original = """
                <p>共用题干</p><div data-kb-role="group" data-columns="1"><div data-item-key="p1">选择
                <ol><li><strong>A. </strong>甲</li><li><strong>B. </strong>乙</li></ol></div>
                <div data-item-key="p2">填空</div></div>
                """;
        String edited = original.replace("选择", "请选择").replace("乙", "修改后的选项");
        when(mapper.lockCopy(7, 33)).thenReturn(row(33, 71, 2, original));
        when(mapper.copySnapshot(7, 33)).thenReturn(new SnapshotRow(51, """
                {"questionId":"33","metadata":{"methods":[{"name":"比较","methodCode":"COMPARE"}]},
                 "items":[{"key":"p1","questionType":"CHOICE","stem":"选择","stemHtml":"选择",
                   "options":[{"key":"A","text":"甲"},{"key":"B","text":"乙"}]},
                   {"key":"p2","questionType":"FILL","stem":"填空","stemHtml":"填空"}]}
                """));
        assertStatus(400, () -> service.updateCopy(33,
                new Edit("2", "标题", original.replace("p2", "renumbered"), null, null)));
        verify(mapper, never()).updateCopy(eq(7L), eq(33L), eq(2L), any());
        when(mapper.updateCopy(eq(7L), eq(33L), eq(2L), any())).thenReturn(1);
        when(mapper.copy(7, 33)).thenReturn(row(33, 71, 3, edited));
        assertEquals("3", service.updateCopy(33, new Edit("2", "新标题", edited, null, null)).rowVersion());
        verify(shared).savePersonal(eq(33L), eq(3L), argThat(record ->
                "COMPARE".equals(record.path("metadata").path("methods").get(0).path("methodCode").asString())
                        && "修改后的选项".equals(record.path("items").get(0).path("options").get(1).path("text").asString())
                        && "p2".equals(record.path("items").get(1).path("key").asString())),
                anyString(), eq(List.of()), eq("personal-test"));
        verifyNoInteractions(questions);
    }

    @Test
    void favoritesUseOwnerAndPublicAvailabilityWithoutExposingWithdrawnContent() {
        login(7);
        when(mapper.favorites(7, null, null, null, null, false))
                .thenReturn(List.of(new FavoriteRow(71, LocalDateTime.now())));
        when(questions.list(any())).thenReturn(List.of());
        var row = service.favorites(1, 20, null, null, null).rows().get(0);
        assertEquals("71", row.sourceQuestionId());
        assertFalse(row.available());
        assertEquals(null, row.stemHtml());
        service.unfavorite(71);
        verify(mapper).deleteFavorite(7, 71);

        when(reviews.approvalJson()).thenReturn("[]");
        service.favorites(1, 20, "50%", "MATH", "CHOICE");
        verify(mapper).favorites(7, "50!%", "MATH", "CHOICE", "[]", false);
        service.list(1, 20, "_题", "SCIENCE", "FILL", null);
        verify(mapper).copies(7, "!_题", "SCIENCE", "FILL", null);
    }

    private static CopyRow row(long id, long source, long version, String stem) {
        return new CopyRow(id, source, version, "标题", "MATH", "CHOICE", stem, null, null,
                LocalDateTime.now(), LocalDateTime.now(), null, false, false);
    }

    private static void login(long id) {
        SysUser user = new SysUser(id);
        user.setUserName("personal-test");
        LoginUser login = new LoginUser(id, null, user, Set.of("*:*:*"));
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(login, null, List.of()));
    }

    private static void assertStatus(int code, Runnable action) {
        assertEquals(code, assertThrows(ServiceException.class, action::run).getCode());
    }
}
