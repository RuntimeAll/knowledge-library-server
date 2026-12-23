package com.ruoyi.web.controller.knowledge;

import com.ruoyi.common.core.domain.entity.SysUser;
import com.ruoyi.common.core.domain.model.LoginUser;
import com.ruoyi.framework.web.service.PermissionService;
import com.ruoyi.knowledge.search.FindAliases;
import com.ruoyi.knowledge.search.QuestionFinder;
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
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class KbFindControllerTest {
    private static final String LIST="knowledge:question:list";
    private static final String READ="knowledge:question:query";
    private static final String EDIT="knowledge:question:edit";
    private static final String POINT="knowledge:kp:query";
    private static final String WRITE="knowledge:kp:edit";
    private final QuestionFinder finder=mock(QuestionFinder.class);
    private final FindAliases aliases=mock(FindAliases.class);

    @Configuration
    @EnableMethodSecurity(proxyTargetClass=true)
    static class SecurityConfiguration {}

    @AfterEach void clear() {
        SecurityContextHolder.clearContext();
        RequestContextHolder.resetRequestAttributes();
    }

    private void login(String... permissions) {
        var user=new SysUser();
        user.setUserId(77L);
        user.setUserName("test-actor");
        var principal=new LoginUser(77L,null,user,Set.of(permissions));
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal,null,List.of()));
    }

    private AnnotationConfigApplicationContext context(String profile) {
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()));
        var ctx=new AnnotationConfigApplicationContext();
        ctx.getEnvironment().setActiveProfiles(profile);
        ctx.register(SecurityConfiguration.class);
        ctx.registerBean("ss",PermissionService.class,PermissionService::new);
        ctx.registerBean(KbFindController.class,()->new KbFindController(finder,aliases));
        ctx.refresh();
        return ctx;
    }

    @Test void conditionalRoute() {
        try (var ctx=context("default")) {
            assertTrue(ctx.getBeansOfType(KbFindController.class).isEmpty());
        }
    }

    @Test void requireBothReadsAndSeparateMaintenance() {
        try (var ctx=context("knowledge-v2")) {
            var c=ctx.getBean(KbFindController.class);
            for (var permission:List.of(LIST,READ,EDIT)) {
                login(permission);
                assertThrows(AccessDeniedException.class,()->c.find(Map.of()));
                assertThrows(AccessDeniedException.class,()->c.detail(Map.of()));
            }
            login(LIST,READ);
            assertThrows(AccessDeniedException.class,()->c.register(Map.of("type","METHOD")));
            assertThrows(AccessDeniedException.class,()->c.options("KP","MATH","平均数"));
            assertThrows(AccessDeniedException.class,()->c.retire("METHOD","2"));
            login(LIST,READ,WRITE,EDIT);
            assertThrows(AccessDeniedException.class,()->c.register(Map.of("type","KP")));
            verifyNoInteractions(finder,aliases);
            c.register(Map.of("type","METHOD"));
            verify(aliases).add(Map.of("type","METHOD"),"test-actor");
            login(LIST,READ,POINT,WRITE);
            assertThrows(AccessDeniedException.class,()->c.options("METHOD","MATH","逐对"));
            c.options("KP","MATH","平均数");
            c.retire("KP","8");
            verify(aliases).retire("KP","8","test-actor");
        }
    }

    @Test void mvcPreservesPartialCount() throws Exception {
        try (var ctx=context("task-center-local")) {
            login(LIST,READ);
            var c=ctx.getBean(KbFindController.class);
            when(finder.find(Map.of("text","平均数"))).thenReturn(new QuestionFinder.Reply(2,0,2,List.of("部分待核"),
                    true,List.of(),null,List.of(),List.of(),List.of(),List.of()));
            MockMvcBuilders.standaloneSetup(c).build().perform(post("/knowledge/question/find")
                    .contentType("application/json").content("{\"text\":\"平均数\"}"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200))
                    .andExpect(jsonPath("$.data.gap").value(2)).andExpect(jsonPath("$.data.results").isEmpty())
                    .andExpect(jsonPath("$.data.candidateSearchLimited").value(true));
        }
    }
}
