package com.ruoyi.web.controller.knowledge;

import com.ruoyi.common.core.domain.entity.SysUser;
import com.ruoyi.common.core.domain.model.LoginUser;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.framework.web.service.PermissionService;
import com.ruoyi.knowledge.composition.KbPaperQuestionScopeService;
import com.ruoyi.knowledge.composition.KbPaperQuestionScopeService.Query;
import com.ruoyi.knowledge.composition.KbPaperQuestionScopeService.Scope;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class KbPaperQuestionScopeControllerTest {
    private static final String MATERIAL = "knowledge:material:query";
    private static final String QUESTION = "knowledge:question:query";
    private final KbPaperQuestionScopeService scopes = mock(KbPaperQuestionScopeService.class);

    @Configuration
    @EnableMethodSecurity(proxyTargetClass = true)
    static class SecurityConfiguration {}

    @AfterEach void clear() {
        SecurityContextHolder.clearContext();
        RequestContextHolder.resetRequestAttributes();
    }

    private static void login(String... permissions) {
        var user = new SysUser();
        user.setUserId(77L);
        var principal = new LoginUser(77L, null, user, Set.of(permissions));
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, List.of()));
    }

    @Test void needsBothReadPermissionsOnTheOptInProfile() {
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()));
        try (var context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().setActiveProfiles("knowledge-v2");
            context.register(SecurityConfiguration.class);
            context.registerBean("ss", PermissionService.class, PermissionService::new);
            context.registerBean(KbPaperQuestionScopeController.class, () -> new KbPaperQuestionScopeController(scopes));
            context.refresh();
            var controller = context.getBean(KbPaperQuestionScopeController.class);
            var params = new LinkedMultiValueMap<String, String>();
            params.add("slotId", "s25");
            login(MATERIAL);
            assertThrows(AccessDeniedException.class, () -> controller.read(8, 3, params));
            login(QUESTION);
            assertThrows(AccessDeniedException.class, () -> controller.read(8, 3, params));
            verifyNoInteractions(scopes);
            login(MATERIAL, QUESTION);
            controller.read(8, 3, params);
            verify(scopes).read(8, 3, new Query("s25", null, null, null, null, null));
        }
    }

    @Test void routePreservesGuardsAndUsesStringIds() throws Exception {
        String hash = "f".repeat(64);
        String id = "9007199254740993";
        var query = new Query("s25", "P2", id, "7", "44", hash);
        when(scopes.read(8, 3, query)).thenReturn(new Scope("8", 3, "s25", 25, id, "7", "44", hash,
                "P2", List.of("P1","P2"), "CURRENT_PART", true, true, List.of(), "<p>common</p>", "part", List.of()));
        var mvc = MockMvcBuilders.standaloneSetup(new KbPaperQuestionScopeController(scopes)).build();
        mvc.perform(get("/knowledge/material/8/versions/3/question-scope").param("slotId", "s25")
                .param("partKey", "P2").param("questionId", id).param("rowVersion", "7")
                .param("contentRevisionId", "44").param("contentHash", hash))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.questionId").isString()).andExpect(jsonPath("$.data.questionId").value(id))
                .andExpect(jsonPath("$.data.partKey").value("P2")).andExpect(jsonPath("$.data.number").value(25))
                .andExpect(jsonPath("$.data.usable").value(true)).andExpect(jsonPath("$.data.missing").isEmpty());
    }

    @Test void duplicateMisspelledAndBlankKeysCannotWidenSelection() {
        var controller = new KbPaperQuestionScopeController(scopes);
        var params = new LinkedMultiValueMap<String, String>();
        assertEquals(400, assertThrows(ServiceException.class, () -> controller.read(8, 3, params)).getCode());
        params.add("slotId", "s25");
        params.add("partkey", "P2");
        assertEquals(400, assertThrows(ServiceException.class, () -> controller.read(8, 3, params)).getCode());
        params.remove("partkey");
        params.add("partKey", "");
        assertEquals(400, assertThrows(ServiceException.class, () -> controller.read(8, 3, params)).getCode());
        params.set("partKey", "P1");
        params.add("partKey", "P2");
        assertEquals(400, assertThrows(ServiceException.class, () -> controller.read(8, 3, params)).getCode());
        verifyNoInteractions(scopes);
    }
}
