package com.ruoyi.web.core.docs;

import com.ruoyi.common.core.domain.entity.SysUser;
import com.ruoyi.common.core.domain.model.LoginUser;
import com.ruoyi.framework.web.service.TokenService;
import com.ruoyi.knowledge.dto.KbTeacherTextbookDirectory;
import com.ruoyi.knowledge.dto.KbTeacherTextbookDirectory.Resolution;
import com.ruoyi.knowledge.dto.KbTeacherTextbookDirectory.UnavailableReason;
import com.ruoyi.knowledge.service.impl.KbTeacherTextbookDirectoryService;
import com.ruoyi.web.controller.knowledge.KbTeacherTextbookDirectoryController;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.parameters.Parameter;
import jakarta.servlet.Filter;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.method.HandlerMethod;

import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = IsolatedApiApplication.class, properties = {
    "spring.config.location=optional:classpath:/api-docs-test-missing.yml",
    "springdoc.enable-default-api-docs=false",
    "springdoc.api-docs.version=OPENAPI_3_1",
    "springdoc.use-fqn=true",
    "logging.config=classpath:logback-test.xml",
    "spring.main.banner-mode=off"
})
class KbTeacherTextbookDirectoryHttpTest {
    private static final String PATH = "/knowledge/question/textbook-directory";

    @Autowired WebApplicationContext context;
    @Autowired TokenService tokens;
    @Autowired KbTeacherTextbookDirectoryService directories;
    private MockMvc mvc;

    @BeforeEach void setup() {
        reset(tokens, directories);
        SecurityContextHolder.clearContext();
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", Filter.class)).build();
    }

    @AfterEach void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void ordinaryQuestionReaderGetsMinimalNavigationWithExplicitNulls() throws Exception {
        login(Set.of("knowledge:question:list"));
        when(directories.get("MATH", "JUNIOR", "ZHEJIAO", "G7", "FIRST", "16"))
                .thenReturn(new KbTeacherTextbookDirectory(Resolution.MATCHED,
                        new KbTeacherTextbookDirectory.Outline("16", "浙教版数学七上", "2024年版", "ZHEJIAO"),
                        List.of(new KbTeacherTextbookDirectory.Node("27", null, "第一章", 1),
                                new KbTeacherTextbookDirectory.Node("31", "27", "第一节", 1)), null, List.of()));

        mvc.perform(directory("G7").param("purpose", "MAINTENANCE").param("status", "DRAFT").param("outlineId", "16"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.length()").value(3))
                .andExpect(jsonPath("$.data.resolution").value("MATCHED"))
                .andExpect(jsonPath("$.data.outline.length()").value(4))
                .andExpect(jsonPath("$.data.outline.id").value("16"))
                .andExpect(jsonPath("$.data.outline.textbookVersion").value("ZHEJIAO"))
                .andExpect(jsonPath("$.data.nodes[0].length()").value(4))
                .andExpect(jsonPath("$.data.nodes[0].id").value("27"))
                .andExpect(jsonPath("$.data.nodes[0].parentId").value(nullValue()))
                .andExpect(jsonPath("$.data.nodes[0].sortOrder").value(1))
                .andExpect(jsonPath("$.data.nodes[1].parentId").value("27"));
        verify(directories).get("MATH", "JUNIOR", "ZHEJIAO", "G7", "FIRST", "16");
        mvc.perform(get("/knowledge/outline/list")).andExpect(jsonPath("$.code").value(403));
        verifyNoMoreInteractions(directories);
    }

    @Test
    void authenticationAndQuestionListPermissionRequired() throws Exception {
        mvc.perform(directory("G7")).andExpect(jsonPath("$.code").value(401));
        login(Set.of("knowledge:outline:list"));
        mvc.perform(directory("G7")).andExpect(jsonPath("$.code").value(403));
        verifyNoInteractions(directories);
    }

    @Test
    void missingParametersAndAmbiguousBooksHaveSeparateResponses() throws Exception {
        login(Set.of("knowledge:question:list"));
        mvc.perform(get(PATH).param("outlineId", "16")).andExpect(jsonPath("$.code").value(400));
        verifyNoInteractions(directories);
        when(directories.get("MATH", "JUNIOR", "ZHEJIAO", "G7", "FIRST", null))
                .thenReturn(new KbTeacherTextbookDirectory(Resolution.AMBIGUOUS, null, List.of(), null, List.of(
                        new KbTeacherTextbookDirectory.Outline("16", "浙教版数学七上", "2024年版", "ZHEJIAO"),
                        new KbTeacherTextbookDirectory.Outline("26", "浙教版数学七上新版", "2026年版", "ZHEJIAO"))));
        mvc.perform(directory("G7")).andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.resolution").value("AMBIGUOUS"))
                .andExpect(jsonPath("$.data.outline").value(nullValue()))
                .andExpect(jsonPath("$.data.nodes").isEmpty())
                .andExpect(jsonPath("$.data.candidates[1].edition").value("2026年版"));
    }

    @Test
    void acceptsTheFourRequiredScopeFieldsAndShowsOnlyAnUnavailableReason() throws Exception {
        login(Set.of("knowledge:question:list"));
        when(directories.get("MATH", "PRIMARY", null, "G2", "FIRST", null))
                .thenReturn(new KbTeacherTextbookDirectory(Resolution.NOT_FOUND, null, List.of(),
                        UnavailableReason.NO_CONFIRMED_TEXTBOOK, List.of()));

        mvc.perform(get(PATH).param("subject", "MATH").param("stage", "PRIMARY")
                        .param("grade", "G2").param("term", "FIRST"))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.resolution").value("NOT_FOUND"))
                .andExpect(jsonPath("$.data.reason").value("NO_CONFIRMED_TEXTBOOK"))
                .andExpect(jsonPath("$.data.outline").value(nullValue()))
                .andExpect(jsonPath("$.data.candidates").doesNotExist())
                .andExpect(jsonPath("$.data.nodes").isEmpty());
        verify(directories).get("MATH", "PRIMARY", null, "G2", "FIRST", null);
    }

    @Test
    void internalContractDistinguishesRequiredScopeAndOptionalEditionInputs() throws Exception {
        var method = KbTeacherTextbookDirectoryController.class.getMethod("textbookDirectory",
                String.class, String.class, String.class, String.class, String.class, String.class);
        var handler = new HandlerMethod(context.getBean(KbTeacherTextbookDirectoryController.class), method);
        var operation = new CoreApiDocumentation(new CoreApiContracts(), false).customize(new Operation(), handler);
        assertEquals("question.textbookDirectory", operation.getOperationId());
        assertEquals(List.of("subject", "stage", "textbookVersion", "grade", "term", "outlineId"),
                operation.getParameters().stream().map(Parameter::getName).toList());
        assertEquals(List.of("subject", "stage", "grade", "term"), operation.getParameters().stream()
                .filter(parameter -> Boolean.TRUE.equals(parameter.getRequired())).map(Parameter::getName).toList());
        assertEquals(List.of("PRD-112"), operation.getExtensions().get("x-kb-prd-refs"));
    }

    private static MockHttpServletRequestBuilder directory(String grade) {
        return get(PATH).param("subject", "MATH").param("stage", "JUNIOR").param("textbookVersion", "ZHEJIAO")
                .param("grade", grade).param("term", "FIRST");
    }

    private void login(Set<String> permissions) {
        var account = new SysUser();
        account.setUserId(78L);
        account.setUserName("isolated-question-reader");
        when(tokens.getLoginUser(any())).thenReturn(new LoginUser(78L, 1L, account, permissions));
    }
}
