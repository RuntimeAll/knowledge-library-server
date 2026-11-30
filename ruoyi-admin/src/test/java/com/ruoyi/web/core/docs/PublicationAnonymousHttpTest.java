package com.ruoyi.web.core.docs;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.ruoyi.framework.web.service.TokenService;
import com.ruoyi.knowledge.publication.PublicationException;
import com.ruoyi.knowledge.publication.PublicationMaterialLinkService;
import com.ruoyi.knowledge.publication.PublicationMaterialLinks.DeferredWork;
import com.ruoyi.knowledge.publication.PublicationMaterialLinks.Link;
import com.ruoyi.knowledge.publication.PublicationModels;
import com.ruoyi.knowledge.publication.PublicationPublicService;
import com.ruoyi.knowledge.publication.PublicationService;
import com.ruoyi.knowledge.storage.IKbAssetService;
import com.ruoyi.knowledge.storage.domain.KbAsset;
import com.ruoyi.web.controller.knowledge.PublicationErrorHandler;
import com.ruoyi.web.core.config.PublicationPageShell;
import com.ruoyi.web.controller.knowledge.PublicationPublicErrorHandler;
import jakarta.servlet.Filter;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/** Real MVC binding/security/advice; no SQL, storage client or account is started. */
@SpringBootTest(classes = IsolatedApiApplication.class, properties = {
    "spring.config.location=optional:classpath:/api-docs-test-missing.yml",
    "springdoc.enable-default-api-docs=false", "springdoc.api-docs.version=OPENAPI_3_1", "springdoc.use-fqn=true",
    "logging.config=classpath:logback-test.xml", "logging.level.root=WARN", "spring.main.banner-mode=off"
})
@Import({PublicationErrorHandler.class, PublicationPublicErrorHandler.class})
class PublicationAnonymousHttpTest {
    private static final String CODE = "0123456789abcdef0123456789abcdef";
    private static final String BASE = "/public/publications/" + CODE;
    @Autowired WebApplicationContext context;
    @Autowired TokenService tokens;
    @Autowired PublicationPublicService publications;
    @Autowired PublicationMaterialLinkService materialLinks;
    @Autowired PublicationService administration;
    @Autowired IKbAssetService assets;
    @Autowired PublicationPageShell pageShell;
    private MockMvc mvc;

    @BeforeEach void setup() {
        reset(tokens, publications, administration, assets, pageShell, materialLinks);
        SecurityContextHolder.clearContext();
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", Filter.class)).build();
    }
    @AfterEach void clear() { SecurityContextHolder.clearContext(); }

    @Test void fiveShareGetRoutesAreAnonymousButPostAndAdminRoutesAreNot() throws Exception {
        when(publications.get(CODE)).thenReturn(new PublicationModels.PublicPublication(CODE, "1", "资料", "ON_SALE",
                "标题", "正文", null, List.of(), List.of(), List.of(), new PublicationModels.RelationCounts(1, 1, 1, 1, 1)));
        when(publications.materials(CODE, "BODY", null, null)).thenReturn(new PublicationModels.Materials("BODY", "1", null, null, "正文"));
        when(publications.relations(eq(CODE), any())).thenReturn(new PublicationModels.Page<>(List.of(), 0));
        KbAsset asset = asset();
        when(publications.asset(CODE, 111L, 1L, null)).thenReturn(asset);
        when(publications.page(CODE)).thenReturn(asset);
        when(assets.openContent(111L)).thenAnswer(ignored -> new ByteArrayInputStream(new byte[]{1, 2, 3}));
        mvc.perform(get(BASE)).andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("ON_SALE"));
        mvc.perform(get(BASE + "/materials").param("kind", "BODY")).andExpect(status().isOk()).andExpect(jsonPath("$.data.text").value("正文"));
        mvc.perform(get(BASE + "/relations").param("objectType", "QUESTION")).andExpect(status().isOk()).andExpect(jsonPath("$.rows").isArray());
        mvc.perform(get(BASE + "/assets/111/content").param("contentVersion", "1")).andExpect(status().isOk()).andExpect(content().bytes(new byte[]{1, 2, 3}));
        mvc.perform(get("/p/" + CODE)).andExpect(status().isOk()).andExpect(content().bytes(new byte[]{1, 2, 3}));
        clearInvocations(publications, assets);
        for (String path : List.of(BASE, BASE + "/materials", BASE + "/relations", BASE + "/assets/111/content",
                "/p/" + CODE, "/publication-static/assets/app-abcdef.js", "/knowledge/publications/1/sale")) {
            mvc.perform(post(path)).andExpect(jsonPath("$.code").value(401));
        }
        mvc.perform(get("/knowledge/publications/1")).andExpect(jsonPath("$.code").value(401));
        verifyNoInteractions(publications, assets, administration);
    }

    @Test void bothLinksUseTheSamePageShellAndExpeditedReadsStayAnonymousAndScoped() throws Exception {
        String token = "0".repeat(64);
        String pagePath = "/public/publications/material-links/7/12/" + token;
        byte[] shell = "<!doctype html><html><script type=module src=/publication-static/assets/app.js></script><div id=app></div></html>"
                .getBytes(StandardCharsets.UTF_8);
        when(pageShell.read()).thenReturn(shell);
        when(publications.page(CODE)).thenReturn(asset());
        var normal = mvc.perform(get("/p/" + CODE)).andExpect(status().isOk()).andExpect(content().bytes(shell))
                .andReturn().getResponse();
        mvc.perform(get(pagePath)).andExpect(status().isOk()).andExpect(content().bytes(shell))
                .andExpect(content().contentType(normal.getContentType()))
                .andExpect(header().string("Content-Security-Policy", normal.getHeader("Content-Security-Policy")))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("Referrer-Policy", "no-referrer"));
        verify(materialLinks).page(7L, 12L, token);

        var product = new PublicationModels.PublicProduct("31", "学生版", null,
                "11", "学生版.pdf", "application/pdf", pagePath + "/assets/11");
        when(materialLinks.view(7L, 12L, token)).thenReturn(new PublicationModels.PublicPublication(null, "1",
                "三份资料", "ON_SALE", "标题", "正文", "说明", List.of(), List.of(product), List.of(), null, List.of("七上")));
        mvc.perform(get(pagePath + "/view")).andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("Referrer-Policy", "no-referrer"))
                .andExpect(jsonPath("$.data.status").value("ON_SALE"))
                .andExpect(jsonPath("$.data.contentVersion").value("1"))
                .andExpect(jsonPath("$.data.topicKeywords[0]").value("七上"))
                .andExpect(jsonPath("$.data.products[0].contentUrl").value(pagePath + "/assets/11"))
                .andExpect(jsonPath("$.data.relationCounts").doesNotExist());

        when(materialLinks.materials(7L, 12L, token, "BODY", null, null))
                .thenReturn(new PublicationModels.Materials("BODY", "1", null, null, "正文"));
        mvc.perform(get(pagePath + "/materials").param("kind", "BODY")).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.text").value("正文"));
        mvc.perform(get(pagePath + "/materials")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(400));

        when(materialLinks.asset(7L, 12L, token, 11L)).thenReturn(asset());
        when(assets.openContent(11L)).thenReturn(new ByteArrayInputStream(new byte[]{1, 2, 3}));
        mvc.perform(get(pagePath + "/assets/11")).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store")).andExpect(content().bytes(new byte[]{1, 2, 3}));
        var unavailable = new PublicationException(404, "SHARE_UNAVAILABLE", "not scoped");
        when(materialLinks.asset(7L, 12L, token, 99L)).thenThrow(unavailable);
        when(materialLinks.materials(7L, 12L, token, "IMAGES", "ONE", 99L)).thenThrow(unavailable);
        mvc.perform(get(pagePath + "/assets/99")).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value(404));
        mvc.perform(get(pagePath + "/materials").param("kind", "IMAGES").param("scope", "ONE").param("assetId", "99"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value(404));
        verify(assets, never()).openContent(99L);
        for (String path : List.of(pagePath, pagePath + "/view", pagePath + "/materials", pagePath + "/assets/11")) {
            mvc.perform(post(path)).andExpect(jsonPath("$.code").value(401));
        }
        mvc.perform(get("/knowledge/publications/7/material-link")).andExpect(jsonPath("$.code").value(401));
    }

    @Test void expeditedPageDoesNotServeAnAlternativeWhenTheSharedShellIsUnavailable() throws Exception {
        String token = "0".repeat(64);
        String pagePath = "/public/publications/material-links/7/12/" + token;
        mvc.perform(get(pagePath)).andExpect(status().isServiceUnavailable())
                .andExpect(content().contentTypeCompatibleWith("application/json"))
                .andExpect(header().string("Cache-Control", "no-store")).andExpect(jsonPath("$.code").value(503));
        verify(materialLinks).page(7L, 12L, token);
        verify(pageShell).read();
        verifyNoInteractions(assets);
    }

    @Test void expeditedIssueRequiresSalePermissionAndBindsOnlyTypedCommand() throws Exception {
        String path = "/knowledge/publications/7/material-link";
        String body = """
                {"operationKey":"issue","expectedRowVersion":"0","contentVersion":"1","reason":"已核实成品"}
                """;
        var user = new com.ruoyi.common.core.domain.entity.SysUser();
        user.setUserId(78L); user.setUserName("publication-editor");
        var queryOnly = new com.ruoyi.common.core.domain.model.LoginUser(78L, 1L, user,
                java.util.Set.of("knowledge:publication:query"));
        when(tokens.getLoginUser(any())).thenReturn(queryOnly);
        mvc.perform(post(path).header("Authorization", "Bearer isolated").contentType("application/json").content(body))
                .andExpect(jsonPath("$.code").value(403));
        mvc.perform(get(path).header("Authorization", "Bearer isolated")).andExpect(jsonPath("$.code").value(403));
        verifyNoInteractions(materialLinks);
        var seller = new com.ruoyi.common.core.domain.model.LoginUser(78L, 1L, user,
                java.util.Set.of("knowledge:publication:query", "knowledge:publication:sale"));
        when(tokens.getLoginUser(any())).thenReturn(seller);
        when(materialLinks.issue(eq(7L), any())).thenThrow(new PublicationException(422, "MATERIAL_LINK_BLOCKED", "每份PDF需有已核实的网盘对应"))
                .thenReturn(new Link("https://test.example/scoped", "1", "12", true, "EXPEDITED", "ON_SALE",
                        List.of(new DeferredWork("QUESTION_CATALOG_REVIEW", "PENDING", "题单待补"))));
        mvc.perform(post(path).header("Authorization", "Bearer isolated").contentType("application/json")
                        .content(body.replace("\"issue\"", "\"issue\",\"saleStatus\":\"ON_SALE\"")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.data.errorCode").value("INVALID_REQUEST"));
        mvc.perform(post(path).header("Authorization", "Bearer isolated").contentType("application/json").content(body))
                .andExpect(jsonPath("$.data.errorCode").value("MATERIAL_LINK_BLOCKED"));
        mvc.perform(post(path).header("Authorization", "Bearer isolated").contentType("application/json").content(body))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.saleMode").value("EXPEDITED"))
                .andExpect(jsonPath("$.data.saleStatus").value("ON_SALE"))
                .andExpect(jsonPath("$.data.deferredWork[0].status").value("PENDING"));
    }

    @Test void existingShareUsesCurrentShellWithoutRewritingArchivedAssetOrBypassingGate() throws Exception {
        byte[] currentShell = "<!doctype html><title>Current publication</title>".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        when(publications.page(CODE)).thenReturn(asset());
        when(pageShell.read()).thenReturn(currentShell);
        mvc.perform(get("/p/" + CODE)).andExpect(status().isOk()).andExpect(content().bytes(currentShell))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().exists("Content-Security-Policy"));
        verifyNoInteractions(assets);

        clearInvocations(pageShell);
        when(publications.page(CODE)).thenThrow(new PublicationException(404, "SHARE_UNAVAILABLE", "revoked"));
        mvc.perform(get("/p/" + CODE)).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value(404));
        verifyNoInteractions(assets, pageShell);
    }

    @Test void publicSqlAndFileErrorsAreFixed503WithoutDiagnosticsOrOldAssetHeaders() throws Exception {
        String privateMessage = "SELECT secret FROM kb_question at /private/server/credentials";
        when(publications.relations(eq(CODE), any())).thenThrow(new IllegalStateException(privateMessage));
        var sql = mvc.perform(get(BASE + "/relations").param("objectType", "QUESTION"))
                .andExpect(status().isServiceUnavailable()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value(503)).andExpect(jsonPath("$.msg").value("资料暂不可用，请稍后重试"))
                .andReturn().getResponse();
        assertFalse(sql.getContentAsString().contains("SELECT")); assertFalse(sql.getContentAsString().contains("/private/"));
        when(publications.asset(CODE, 111L, 1L, null)).thenReturn(asset());
        when(assets.openContent(111L)).thenThrow(new IllegalStateException(privateMessage));
        var file = mvc.perform(get(BASE + "/assets/111/content").param("contentVersion", "1"))
                .andExpect(status().isServiceUnavailable()).andExpect(content().contentTypeCompatibleWith("application/json"))
                .andExpect(jsonPath("$.code").value(503)).andReturn().getResponse();
        assertNotEquals("3", file.getHeader("Content-Length"));
        assertFalse(file.getContentAsString().contains(privateMessage));
    }

    @Test void invalidQueryBindingReturns400AndTypedPublicErrorIsSanitized() throws Exception {
        mvc.perform(get(BASE + "/materials")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(400));
        mvc.perform(get(BASE + "/relations").param("objectType", "QUESTION").param("pageSize", "not-an-int"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(400))
                .andExpect(header().string("Cache-Control", "no-store"));
        when(publications.get(CODE)).thenThrow(new PublicationException(403, "FORBIDDEN", "private actor path"));
        mvc.perform(get(BASE)).andExpect(status().isNotFound()).andExpect(jsonPath("$.msg").value("该分享资料不可用"))
                .andExpect(jsonPath("$.data").doesNotExist());
    }

    @Test void administrativePermissionErrorsKeepTheirBusinessCode() throws Exception {
        var user = new com.ruoyi.common.core.domain.entity.SysUser();
        user.setUserId(77L); user.setUserName("query-only");
        var login = new com.ruoyi.common.core.domain.model.LoginUser(77L, 1L, user,
                java.util.Set.of("knowledge:publication:query"));
        when(tokens.getLoginUser(any())).thenReturn(login);
        when(administration.detail(1L)).thenThrow(new PublicationException(403, "FORBIDDEN", "无权管理"));
        mvc.perform(get("/knowledge/publications/1").header("Authorization", "Bearer isolated"))
                .andExpect(jsonPath("$.code").value(403)).andExpect(jsonPath("$.msg").value("无权管理"));
        mvc.perform(post("/knowledge/publications/1/sale").header("Authorization", "Bearer isolated")
                        .contentType("application/json").content("{\"operationKey\":\"attempt-sale\"}"))
                .andExpect(jsonPath("$.code").value(403));
    }

    @Test void administrativeInvalidBodiesAndBindingsAre400WithoutJacksonDiagnostics() throws Exception {
        var user = new com.ruoyi.common.core.domain.entity.SysUser();
        user.setUserId(78L); user.setUserName("publication-editor");
        var login = new com.ruoyi.common.core.domain.model.LoginUser(78L, 1L, user,
                java.util.Set.of("knowledge:publication:add", "knowledge:publication:list"));
        when(tokens.getLoginUser(any())).thenReturn(login);
        for (String body : List.of("{\"operationKey\":\"invalid-actor\",\"actor\":\"forged-user\"}",
                "{\"operationKey\":", "{\"operationKey\":\" \"}")) {
            var response = mvc.perform(post("/knowledge/publications").header("Authorization", "Bearer isolated")
                            .contentType("application/json").content(body))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(400))
                    .andExpect(jsonPath("$.data.errorCode").value("INVALID_REQUEST"))
                    .andExpect(jsonPath("$.msg").value("请求参数无效"))
                    .andExpect(header().string("Cache-Control", "no-store"))
                    .andReturn().getResponse();
            assertFalse(response.getContentAsString().contains("jackson"));
            assertFalse(response.getContentAsString().contains("forged-user"));
        }
        mvc.perform(get("/knowledge/publications").header("Authorization", "Bearer isolated").param("pageSize", "invalid"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.data.errorCode").value("INVALID_REQUEST"));
        verifyNoInteractions(administration);
    }

    private static KbAsset asset() {
        KbAsset asset = new KbAsset(); asset.setAssetId(111L); asset.setContentType("image/png");
        asset.setOriginalName("sample.png"); asset.setFileSize(3L); return asset;
    }
}
