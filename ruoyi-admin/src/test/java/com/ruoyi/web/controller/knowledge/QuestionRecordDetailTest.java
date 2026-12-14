package com.ruoyi.web.controller.knowledge;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.core.domain.entity.SysUser;
import com.ruoyi.common.core.domain.model.LoginUser;
import com.ruoyi.framework.web.service.TokenService;
import com.ruoyi.web.core.docs.IsolatedApiApplication;
import jakarta.servlet.Filter;
import com.ruoyi.knowledge.domain.KbQuestion;
import com.ruoyi.knowledge.html.KbHtmlCodec;
import com.ruoyi.knowledge.importing.KbRecordHtmlConverter;
import com.ruoyi.knowledge.importing.dto.KbRecordsRequest;
import com.ruoyi.knowledge.service.IKbQuestionService;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.WebApplicationContext;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(classes = IsolatedApiApplication.class, properties = {
    "spring.config.location=optional:classpath:/api-docs-test-missing.yml",
    "springdoc.enable-default-api-docs=false", "springdoc.api-docs.version=OPENAPI_3_1", "springdoc.use-fqn=true",
    "logging.config=classpath:logback-test.xml", "logging.level.root=WARN", "spring.main.banner-mode=off"
})
class QuestionRecordDetailTest {
    @Autowired private WebApplicationContext context;
    @Autowired private IKbQuestionService service;
    @Autowired private TokenService tokens;
    private MockMvc mvc;
    private final JsonMapper json = JsonMapper.builder().build();

    @BeforeEach void setup() {
        reset(service, tokens);
        SecurityContextHolder.clearContext();
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", Filter.class)).build();
        grant("knowledge:question:query");
    }

    private void grant(String permission) {
        var user = new SysUser();
        user.setUserId(77L);
        user.setUserName("admin-test");
        when(tokens.getLoginUser(any())).thenReturn(new LoginUser(77L, null, user, Set.of(permission)));
    }

    @AfterEach void clear() { SecurityContextHolder.clearContext(); }

    private KbQuestion question(String type, String stem) {
        var data = new KbQuestion();
        data.setId(Long.MAX_VALUE);
        data.setRowVersion(4L);
        data.setSubject("MATH");
        data.setQuestionType(type);
        data.setKpIds(List.of(Long.MAX_VALUE - 1));
        data.setStemHtml(stem);
        data.setAssetIds(List.of(12L));
        return data;
    }

    private JsonNode detail(boolean includeRecord) throws Exception {
        var request = get("/knowledge/question/{id}", Long.MAX_VALUE);
        if (includeRecord) request.param("includeRecord", "true");
        return json.readTree(mvc.perform(request).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    @Test void normalizedIntakeReadsOptionsInOriginalOrderAndKeepsResources() throws Exception {
        var input = json.readValue("""
                {"schemaVersion":"kb-question-records/v1","idempotencyKey":"record-test",
                 "resources":[{"key":"figure.png","assetId":"12"}],
                 "records":[{"clientKey":"one","stem":"选出正确选项","metadata":{"questionType":"CHOICE"},
                   "options":[{"key":"B","html":"<img src='figure.png'>"},
                              {"key":"A","html":"<span data-latex='x'>x</span>"}]}]}
                """, KbRecordsRequest.class);
        var codec = new KbHtmlCodec();
        var article = codec.readArticle(codec.readArticles(new KbRecordHtmlConverter().convert(input)).get(0));
        String savedHtml = codec.sanitize(article.stem());
        when(service.get(Long.MAX_VALUE)).thenAnswer(call -> question("CHOICE", savedHtml));

        var oldData = detail(false).get("data");
        assertFalse(oldData.has("record"));
        assertFalse(oldData.has("recordOptionStatus"));
        assertFalse(oldData.has("recordProjectionVersion"));
        var data = detail(true).get("data");
        var record = data.get("record");
        assertEquals(savedHtml, data.get("stemHtml").asText());
        assertEquals("question-detail/v1", data.get("recordProjectionVersion").asText());
        assertEquals("STRUCTURED", data.get("recordOptionStatus").asText());
        assertEquals(String.valueOf(Long.MAX_VALUE), record.get("questionId").textValue());
        assertEquals("4", record.get("rowVersion").textValue());
        assertEquals(String.valueOf(Long.MAX_VALUE - 1), record.at("/metadata/kpIds/0").textValue());
        assertFalse(record.get("stemHtml").asText().contains("data-option-key"));
        assertTrue(record.get("stemHtml").asText().contains("选出正确选项"));
        assertEquals(List.of("B", "A"), List.of(record.at("/options/0/key").asText(), record.at("/options/1/key").asText()));
        assertTrue(record.at("/options/0/html").asText().contains("kb-asset:12"));
        assertEquals("12", data.at("/assetIds/0").textValue());
        assertTrue(record.at("/options/1/html").asText().contains("data-latex"));
    }

    @Test void chapterNamesAreOnlyIncludedInTheReadRecordProjection() throws Exception {
        when(service.get(Long.MAX_VALUE)).thenAnswer(call -> question("FILL", "<p>读章名</p>"));
        doAnswer(call -> {
            KbQuestion question = call.getArgument(0);
            question.setChapterNames(List.of(new KbQuestion.ChapterName(Long.toString(Long.MAX_VALUE), "单价和总价", "20")));
            return null;
        }).when(service).includeChapterNames(any());

        assertFalse(detail(false).path("data").has("chapterNames"));
        verify(service, never()).includeChapterNames(any());
        var name = detail(true).path("data").path("chapterNames").get(0);
        assertEquals(Long.toString(Long.MAX_VALUE), name.path("id").textValue());
        assertEquals("单价和总价", name.path("name").textValue());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "<p>选择：A. 1　B. 2</p>",
            "<div data-kb-role='options'><div data-option-key='A'>1</div><div data-option-key='B'>2</div></div>另一个小问",
            "<p>普通段落</p><div data-option-key='A'>A</div>",
            "<div data-kb-role='options'><div data-option-key='A'>1</div><div data-option-key='A'>2</div></div>",
            "<div data-kb-role='group'><div data-item-key='1'><div data-kb-role='options'><div data-option-key='A'>1</div><div data-option-key='B'>2</div></div></div><div data-item-key='2'>A.1 B.2</div></div>"
    })
    void ambiguousLegacyChoiceKeepsFullStem(String stem) throws Exception {
        when(service.get(Long.MAX_VALUE)).thenReturn(question("CHOICE", stem));
        var data = detail(true).get("data");
        assertEquals("UNRESOLVED", data.get("recordOptionStatus").asText());
        assertEquals(stem, data.at("/record/stemHtml").asText());
        assertFalse(data.get("record").hasNonNull("options"));
    }

    @Test void nonChoicePreservesStemWithoutAddingOptions() throws Exception {
        when(service.get(Long.MAX_VALUE)).thenReturn(question("FILL", "<p>填空</p>"));
        var data = detail(true).get("data");
        assertEquals("NOT_APPLICABLE", data.get("recordOptionStatus").asText());
        assertEquals("<p>填空</p>", data.at("/record/stemHtml").asText());
    }

    @Test void coreOpenApiDescribesReadOnlyRecordAndOptionalBoolean() throws Exception {
        var response = mvc.perform(get("/v3/api-docs/core")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        var spec = json.readTree(response);
        var op = spec.path("paths").path("/knowledge/question/{id}").path("get");
        assertEquals("question.get", op.path("operationId").asText());
        var flag = op.get("parameters").values().stream()
                .filter(p -> "includeRecord".equals(p.path("name").asText())).findFirst().orElseThrow();
        assertEquals("boolean", flag.at("/schema/type").asText());
        assertFalse(flag.path("required").asBoolean());
        var schemas = spec.at("/components/schemas");
        var props = schemas.get("com.ruoyi.knowledge.domain.KbQuestion.Response").get("properties");
        var projected = props.at("/record/anyOf/0");
        assertTrue(projected.path("readOnly").asBoolean());
        assertTrue(props.at("/recordProjectionVersion/readOnly").asBoolean());
        assertTrue(props.at("/recordOptionStatus/readOnly").asBoolean());
        var recordType = spec.at(projected.get("$ref").asText().substring(1));
        assertTrue(recordType.at("/properties/options/items/$ref").asText().endsWith(".Option.Response"));
    }

    @Test void difficultyOnlyPutUsesExactDecimalsAndRejectsOtherFieldsForV2() throws Exception {
        grant("knowledge:question:edit");
        var coefficient = new java.math.BigDecimal("0.123456789012345678901234567890123456789");
        when(service.updateDifficultyMetadata(any(), eq(true))).thenAnswer(call -> call.getArgument(0));
        String body = """
                {"id":"8644","rowVersion":"3","difficulty":"MEDIUM","difficultyCoefficient":0.123456789012345678901234567890123456789,"remark":null}
                """;
        var route = "/knowledge/question";
        var ok = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(route)
                .contentType("application/json").content(body)).andReturn().getResponse();
        assertEquals(200, json.readTree(ok.getContentAsByteArray()).get("code").intValue());
        var input = org.mockito.ArgumentCaptor.forClass(KbQuestion.class);
        verify(service).updateDifficultyMetadata(input.capture(), eq(true));
        assertEquals(coefficient, input.getValue().getDifficultyCoefficient());
        assertEquals(3L, input.getValue().getRowVersion());
        assertEquals("admin-test", input.getValue().getUpdateBy());

        when(service.updateMetadata(any())).thenThrow(new ServiceException("V2 请使用统一录题入口", 409));
        var denied = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(route)
                .contentType("application/json").content(body.replace("8644", "8645").replace("{", "{\"title\":\"改题面\",")))
                .andReturn().getResponse();
        assertEquals(409, json.readTree(denied.getContentAsByteArray()).get("code").intValue());
        verify(service, times(1)).updateDifficultyMetadata(any(), anyBoolean());
    }

    @Test void permissionIsRequiredBeforeAnyQuestionIsRead() throws Exception {
        reset(tokens);
        assertEquals(401, detail(true).get("code").intValue());
        grant("knowledge:question:list");
        assertEquals(403, detail(true).get("code").intValue());
        verifyNoInteractions(service);
    }

    @Test void missingQuestionUsesSameBusinessFailure() throws Exception {
        when(service.get(Long.MAX_VALUE)).thenThrow(new ServiceException("记录不存在", 404));
        var result = detail(true);
        assertEquals(404, result.get("code").intValue());
        assertFalse(result.hasNonNull("data"));
    }
}
