package com.ruoyi.web.controller.knowledge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.ruoyi.common.core.domain.entity.SysUser;
import com.ruoyi.common.core.domain.model.LoginUser;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.framework.web.service.PermissionService;
import com.ruoyi.knowledge.composition.KbCompositionCatalogService;
import com.ruoyi.knowledge.composition.KbCompositionPreviewService;
import com.ruoyi.knowledge.composition.KbCompositionService;
import com.ruoyi.knowledge.importing.QuestionIntakeService;
import com.ruoyi.knowledge.layout.KbProductV2Preflight;
import com.ruoyi.knowledge.layout.KbRenderServiceImpl;
import com.ruoyi.knowledge.storage.ObjectStorage;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

class KbV2ProductionProfileTest {
    @Configuration
    @EnableMethodSecurity(proxyTargetClass = true)
    static class SecurityConfiguration {}

    private final QuestionIntakeService intake = mock(QuestionIntakeService.class);
    private final ObjectStorage storage = mock(ObjectStorage.class);

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void existingProductionKeepsV2DisabledUntilOptIn() {
        try (var context = start("druid")) {
            assertFalse(context.containsBean("questionIntakeController"));
            assertFalse(context.containsBean("kbCompositionController"));
            assertFalse(context.containsBean("kbProductV2PreflightController"));
        }
    }

    @Test
    void optedInProductionUsesExistingPermissionsAndRejectsTestHeader() throws Exception {
        when(storage.provider()).thenReturn("ALIYUN_OSS");
        try (var context = start("druid", "knowledge-v2")) {
            var controller = context.getBean(QuestionIntakeController.class);
            assertTrue(context.containsBean("kbCompositionController"));
            assertTrue(context.containsBean("kbProductV2PreflightController"));

            login("licensed-editor", "knowledge:import:query");
            assertThrows(AccessDeniedException.class, () -> controller.submit(request(), null));
            verifyNoInteractions(intake);
            controller.get(1L);
            verify(intake).get(1L);

            login("licensed-editor", "knowledge:import:execute");
            assertEquals(400, assertThrows(ServiceException.class,
                    () -> controller.submit(request(), "do-not-use")).getCode());
            assertEquals(404, assertThrows(ServiceException.class, controller::environment).getCode());
            controller.submit(request(), null);
            verify(intake).submit(any(byte[].class), isNull());
        }
    }

    @Test
    void developmentStillRequiresAnIsolatedAccountAndRun() throws Exception {
        when(storage.provider()).thenReturn("LOCAL_FS");
        try (var context = start("druid", "task-center-local")) {
            var controller = context.getBean(QuestionIntakeController.class);
            login("licensed-editor", "knowledge:import:execute");
            assertEquals(403, assertThrows(ServiceException.class,
                    () -> controller.submit(request(), "isolated-run")).getCode());
            login("admin-test", "knowledge:import:execute");
            assertEquals(400, assertThrows(ServiceException.class,
                    () -> controller.submit(request(), null)).getCode());
            verifyNoInteractions(intake);
            controller.submit(request(), "isolated-run");
            verify(intake).submit(any(byte[].class), eq("isolated-run"));
        }
    }

    private AnnotationConfigApplicationContext start(String... profiles) {
        var context = new AnnotationConfigApplicationContext();
        context.getEnvironment().setActiveProfiles(profiles);
        context.register(SecurityConfiguration.class, QuestionIntakeController.class,
                KbCompositionController.class, KbProductV2PreflightController.class);
        context.registerBean("ss", PermissionService.class, PermissionService::new);
        context.registerBean(QuestionIntakeService.class, () -> intake);
        context.registerBean(ObjectStorage.class, () -> storage);
        context.registerBean(KbCompositionService.class, () -> mock(KbCompositionService.class));
        context.registerBean(KbCompositionCatalogService.class, () -> mock(KbCompositionCatalogService.class));
        context.registerBean(KbCompositionPreviewService.class, () -> mock(KbCompositionPreviewService.class));
        context.registerBean(KbProductV2Preflight.class, () -> mock(KbProductV2Preflight.class));
        context.registerBean(KbRenderServiceImpl.class, () -> mock(KbRenderServiceImpl.class));
        context.refresh();
        return context;
    }

    private static MockHttpServletRequest request() {
        var request = new MockHttpServletRequest();
        request.setContent("{}".getBytes(StandardCharsets.UTF_8));
        return request;
    }

    private static void login(String username, String permission) {
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request()));
        SysUser user = new SysUser();
        user.setUserName(username);
        user.setUserId(77L);
        var login = new LoginUser(77L, null, user, Set.of(permission));
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(login, null, List.of()));
    }
}
