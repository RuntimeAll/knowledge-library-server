package com.ruoyi.web.controller.knowledge;

import com.ruoyi.common.exception.ServiceException;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class KbTeachingCollectControllerTest {
    @Test void rejectsUserDecisionsAndRequiresAllExistingPermissions() throws ReflectiveOperationException {
        var input = JsonMapper.builder().build().createObjectNode();
        for (String key : new String[]{"questionId","rowVersion","contentRevisionId","contentHash",
                "solutionJson","comparisonJson"}) { input.put(key, "1"); }
        input.put("preview", true);
        assertTrue(KbTeachingCollectController.parse(input).preview());
        input.put("reviewer", "not-allowed");
        assertThrows(ServiceException.class, () -> KbTeachingCollectController.parse(input));
        input.remove("reviewer");
        input.put("preview", "false");
        assertThrows(ServiceException.class, () -> KbTeachingCollectController.parse(input));
        var auth = KbTeachingCollectController.class.getMethod("collect", JsonNode.class)
                .getAnnotation(PreAuthorize.class).value();
        for (String op : new String[]{"query","edit","approve"}) {
            assertTrue(auth.contains("knowledge:question:" + op));
        }
    }
}
