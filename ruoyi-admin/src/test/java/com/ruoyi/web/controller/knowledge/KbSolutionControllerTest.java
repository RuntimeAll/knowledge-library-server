package com.ruoyi.web.controller.knowledge;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.solution.SolutionContract.Review;
import com.ruoyi.knowledge.solution.SolutionContract.Save;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.util.LinkedMultiValueMap;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class KbSolutionControllerTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final String PIN = """
            {"questionId":"9223372036854775807","rowVersion":"3","contentRevisionId":"376",
             "contentHash":"%s","partKey":"c","requiresPartKeys":["a","b"]}
            """.formatted("a".repeat(64));

    @Test
    void protectedRoutes() {
        var routes = List.of(KbSolutionController.class.getDeclaredMethods()).stream()
                .filter(m -> m.isAnnotationPresent(PreAuthorize.class)).toList();
        assertEquals(4, routes.size());
        for (var m : routes) {
            String rule = m.getAnnotation(PreAuthorize.class).value();
            assertTrue(rule.contains("knowledge:question:query"));
            if ("save".equals(m.getName())) { assertTrue(rule.contains("knowledge:question:edit")); }
            if ("review".equals(m.getName())) { assertTrue(rule.contains("knowledge:question:approve")); }
        }
    }

    @Test
    void pinKeepsOrderAndRejectsDuplicateOrUnknownFields() {
        var query = new LinkedMultiValueMap<String, String>();
        query.add("partKey", "c");
        query.add("requiresPartKeys", "a,b");
        query.add("rowVersion", "3");
        query.add("contentRevisionId", "376");
        query.add("contentHash", "a".repeat(64));
        var pin = KbSolutionController.pin(Long.MAX_VALUE, query, false);
        assertEquals("9223372036854775807", pin.questionId());
        assertEquals(List.of("a", "b"), pin.requiresPartKeys());
        query.add("rowVersion", "3");
        assertThrows(ServiceException.class, () -> KbSolutionController.pin(1, query, false));
        query.set("rowVersion", "3");
        query.add("actorUserId", "1");
        assertThrows(ServiceException.class, () -> KbSolutionController.pin(1, query, false));
    }

    @Test
    void typedBodiesRejectSpoofedValues() {
        String input = """
                {"pin":%s,"solutionKey":"walk","expectedSolutionVersion":0,
                 "steps":[{"key":"s1","text":"复算"}],"conclusion":"三支","evidenceRef":"receipt/1","methods":[],"gaps":[]}
                """.formatted(PIN);
        assertEquals("walk", KbSolutionController.parse(JSON.readTree(input), Save.class).solutionKey());
        assertThrows(ServiceException.class, () -> KbSolutionController.parse(JSON.readTree(input
                .replace("\"gaps\":[]", "\"gaps\":[],\"reviewStatus\":\"VERIFIED\"")), Save.class));
        assertThrows(ServiceException.class, () -> KbSolutionController.parse(JSON.readTree(input
                .replace("\"376\"", "376")), Save.class));
        String review = """
                {"pin":%s,"solutionKey":"walk","expectedSolutionVersion":1,"decision":"VERIFIED","reviewRef":"receipt/2"}
                """.formatted(PIN);
        assertEquals("VERIFIED", KbSolutionController.parse(JSON.readTree(review), Review.class).decision());
    }
}
