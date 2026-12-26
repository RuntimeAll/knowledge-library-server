package com.ruoyi.web.core.docs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ruoyi.common.core.domain.entity.SysUser;
import com.ruoyi.common.core.domain.model.LoginUser;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.framework.web.service.TokenService;
import com.ruoyi.knowledge.productlibrary.ProductLibraryCoverService;
import com.ruoyi.web.controller.knowledge.ProductLibraryCoverController;
import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletRequest;
import io.swagger.v3.oas.models.Operation;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.method.HandlerMethod;

@SpringBootTest(classes = IsolatedApiApplication.class, properties = {
    "spring.config.location=optional:classpath:/api-docs-test-missing.yml",
    "springdoc.enable-default-api-docs=false",
    "springdoc.api-docs.version=OPENAPI_3_1",
    "springdoc.use-fqn=true",
    "logging.config=classpath:logback-test.xml",
    "spring.main.banner-mode=off"
})
class ProductLibraryCoverHttpTest {
    private static final String BASE = "/knowledge/product-library/work-37";
    private static final String PATH = BASE + "/versions/version-2/cover";

    @Autowired WebApplicationContext context;
    @Autowired TokenService tokens;
    @Autowired ProductLibraryCoverService covers;
    private MockMvc mvc;

    @BeforeEach void setup() {
        reset(tokens, covers);
        SecurityContextHolder.clearContext();
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", Filter.class)).build();
    }

    @AfterEach void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test void shelfPermissionOnlyReturnsARealPngAndKeepsOriginalProtected() throws Exception {
        login(Set.of("knowledge:product:list"));
        var output = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(32, 42, BufferedImage.TYPE_INT_RGB), "png", output);
        byte[] png = output.toByteArray();
        when(covers.get("work-37", "version-2")).thenReturn(new ProductLibraryCoverService.Cover(png, "cover-etag"));

        var result = mvc.perform(get(PATH)).andExpect(status().isOk())
                .andExpect(content().contentType("image/png"))
                .andExpect(content().bytes(png))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().doesNotExist("Location"))
                .andExpect(header().doesNotExist("Content-Disposition"))
                .andReturn().getResponse();
        assertNotNull(ImageIO.read(new ByteArrayInputStream(result.getContentAsByteArray())));
        mvc.perform(get(PATH).header(HttpHeaders.IF_NONE_MATCH, result.getHeader(HttpHeaders.ETAG)))
                .andExpect(status().isNotModified()).andExpect(content().bytes(new byte[0]));
        mvc.perform(get(BASE + "/files/member-2")).andExpect(jsonPath("$.code").value(403));
    }

    @Test void onlyFixedAuthenticatedSizesAreAccepted() throws Exception {
        mvc.perform(get(PATH).param("size", "thumb")).andExpect(jsonPath("$.code").value(401));
        login(Set.of("knowledge:product:list"));
        mvc.perform(get(PATH).param("size", "thumb", "preview")).andExpect(status().isBadRequest());
        mvc.perform(get(PATH).param("size", "full")).andExpect(status().isBadRequest());
        mvc.perform(get(PATH).param("size", "thumb").param("assetId", "1")).andExpect(status().isBadRequest());
        verifyNoInteractions(covers);
        for (String size : java.util.List.of("thumb", "preview")) {
            var img = new ProductLibraryCoverService.Cover(new byte[]{4, 7}, "cached-" + size, true);
            when(covers.getSized("work-37", "version-2", "thumb".equals(size))).thenReturn(img);
            mvc.perform(get(PATH).param("size", size)).andExpect(status().isOk())
                    .andExpect(content().bytes(img.png())).andExpect(header().string("X-Cover-Source", "oss"))
                    .andExpect(header().doesNotExist("Location"));
        }
    }

    @Test void missingShelfPermissionAndOutOfScopeParamsNeverCallTheRenderer() throws Exception {
        mvc.perform(get(PATH)).andExpect(jsonPath("$.code").value(401));
        login(Set.of("knowledge:product:query"));
        mvc.perform(get(PATH)).andExpect(jsonPath("$.code").value(403));
        login(Set.of("knowledge:product:list"));
        mvc.perform(get(PATH).param("page", "2")).andExpect(status().isBadRequest());
        mvc.perform(get(PATH).param("assetId", "87")).andExpect(status().isBadRequest());
        verifyNoInteractions(covers);
    }

    @Test void unavailableUncachedResponseRevealsNoSourceMetadata() throws Exception {
        login(Set.of("knowledge:product:list"));
        when(covers.get("work-37", "version-2")).thenThrow(new ServiceException("internal asset reference", 404),
                new ServiceException("busy", 503));
        mvc.perform(get(PATH)).andExpect(status().isNotFound())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(content().bytes(new byte[0]));
        mvc.perform(get(PATH)).andExpect(status().isServiceUnavailable())
                .andExpect(header().string(HttpHeaders.RETRY_AFTER, "2"))
                .andExpect(content().bytes(new byte[0]));
    }

    @Test void coverContractUsesExistingProductGroupAndPngBinary() throws Exception {
        var method = ProductLibraryCoverController.class
                .getMethod("cover", String.class, String.class, HttpServletRequest.class);
        var handler = new HandlerMethod(context.getBean(ProductLibraryCoverController.class), method);
        var operation = new CoreApiDocumentation(new CoreApiContracts(), false).customize(new Operation(), handler);
        assertEquals("productLibrary.cover", operation.getOperationId());
        assertEquals("product", operation.getExtensions().get("x-kb-group"));
        assertEquals(List.of("PRD-112"), operation.getExtensions().get("x-kb-prd-refs"));
        assertEquals(Set.of("pagination", "limits", "idempotency", "concurrency", "partialSuccess", "recovery"),
                ((Map<?, ?>) operation.getExtensions().get("x-kb-invocation-rules")).keySet());
        assertEquals(Map.of("code", 403, "msg", "没有权限，请联系管理员授权"),
                operation.getResponses().get("200").getContent().get("application/json")
                        .getExamples().get("businessFailure").getValue());
        assertEquals("binary", operation.getResponses().get("200").getContent()
                .get("image/png").getSchema().getFormat());
    }

    private void login(Set<String> permissions) {
        var account = new SysUser();
        account.setUserId(78L);
        account.setUserName("isolated-shelf-reader");
        when(tokens.getLoginUser(any())).thenReturn(new LoginUser(78L, 1L, account, permissions));
    }
}
