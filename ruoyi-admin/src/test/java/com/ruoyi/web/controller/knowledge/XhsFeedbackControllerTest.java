package com.ruoyi.web.controller.knowledge;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ruoyi.common.core.domain.entity.SysUser;
import com.ruoyi.common.core.domain.model.LoginUser;
import com.ruoyi.framework.web.service.PermissionService;
import com.ruoyi.knowledge.publication.PublicationException;
import com.ruoyi.knowledge.publication.XhsFeedbackService;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

class XhsFeedbackControllerTest {
    private static final String URL = "/knowledge/publications/7/xhs-feedback";
    private static final String KEY = "a".repeat(64);
    private static final ObjectMapper JSON = new ObjectMapper();
    private final XhsFeedbackService service = mock(XhsFeedbackService.class);

    @Configuration
    @EnableMethodSecurity(proxyTargetClass = true)
    static class SecurityConfiguration { }

    @AfterEach void clear() {
        SecurityContextHolder.clearContext();
        RequestContextHolder.resetRequestAttributes();
    }

    private static void login(String permission) {
        SysUser user = new SysUser();
        user.setUserId(77L);
        user.setUserName("writer");
        LoginUser principal = new LoginUser(77L, null, user, Set.of(permission));
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, List.of()));
    }

    @Test void readAndWriteUseSeparatePermissions() {
        var request = new MockHttpServletRequest();
        request.setContent("{}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var response = new MockHttpServletResponse();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        try (var context = new AnnotationConfigApplicationContext()) {
            context.register(SecurityConfiguration.class);
            context.registerBean("ss", PermissionService.class, PermissionService::new);
            context.registerBean(XhsFeedbackController.class, () -> new XhsFeedbackController(service));
            context.refresh();
            var controller = context.getBean(XhsFeedbackController.class);
            login("knowledge:publication:query");
            assertThrows(AccessDeniedException.class, () -> controller.write(7L, request, response));
            verifyNoInteractions(service);
            controller.read(7L, KEY, response);
            verify(service).read(7L, KEY);
            login("knowledge:publication:edit");
            assertThrows(AccessDeniedException.class, () -> controller.read(7L, KEY, response));
            controller.write(7L, request, response);
            verify(service).write(7L, JSON.createObjectNode());
            verifyNoMoreInteractions(service);
        }
    }

    private MockMvc mvc() {
        return MockMvcBuilders.standaloneSetup(new XhsFeedbackController(service))
                .setControllerAdvice(new PublicationErrorHandler()).build();
    }

    @Test void mvcPreservesZeroAndExplicitUnknownOnBothRoutes() throws Exception {
        String command = "{\"reads\":0,\"likes\":null}";
        var observation = new java.util.LinkedHashMap<String, Object>();
        observation.put("reads", 0);
        observation.put("likes", null);
        Map<String, Object> receipt = Map.of("batchKey", KEY, "publicationId", "7", "contentVersion", 1,
                "status", "RECORDED", "observation", observation, "metricCount", 2);
        when(service.write(7L, JSON.readTree(command))).thenReturn(receipt);
        when(service.read(7L, KEY)).thenReturn(receipt);
        var mvc = mvc();
        for (var call : List.of(post(URL).contentType(MediaType.APPLICATION_JSON).content(command),
                                get(URL + "/" + KEY))) {
            var result = mvc.perform(call).andExpect(status().isOk())
                    .andExpect(header().string("Cache-Control", "no-store")).andReturn();
            var body = JSON.readTree(result.getResponse().getContentAsByteArray());
            assertEquals(200, body.path("code").asInt());
            assertEquals(JSON.readTree(command), body.at("/data/observation"));
            assertEquals(KEY, body.at("/data/batchKey").asText());
        }
    }

    @Test void rejectsMalformedRepeatedTrailingAndOversizedInputWithoutEchoing() throws Exception {
        var mvc = mvc();
        for (String input : List.of("[]", "null", "{\"k\":\"secret\",\"k\":0}", "{} {}", "{\"secret\":",
                                    " ".repeat(1024 * 1024 + 1))) {
            var result = mvc.perform(post(URL).contentType(MediaType.APPLICATION_JSON).content(input))
                    .andExpect(header().string("Cache-Control", "no-store")).andReturn();
            var body = JSON.readTree(result.getResponse().getContentAsByteArray());
            assertEquals(input.length() > 1024 * 1024 ? 413 : 400, body.path("code").asInt());
            assertFalse(body.toString().contains("secret"));
        }
        verifyNoInteractions(service);
    }

    @Test void errorsUsePublicationEnvelope() throws Exception {
        when(service.read(7L, KEY)).thenThrow(new PublicationException(404, "NOT_FOUND", "未找到回流记录"));
        var result = mvc().perform(get(URL + "/" + KEY))
                .andExpect(header().string("Cache-Control", "no-store")).andReturn();
        var body = JSON.readTree(result.getResponse().getContentAsByteArray());
        assertEquals(404, body.path("code").asInt());
        assertEquals("NOT_FOUND", body.at("/data/errorCode").asText());
    }
}
