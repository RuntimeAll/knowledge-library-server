package com.ruoyi.knowledge.taskcenter;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ruoyi.common.exception.ServiceException;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TaskCenterProtocolTest {
    @Test void canonicalAgreesWithMacIncludingNullUnicodeAndArrayOrder() {
        var tree = JSON.parse("{\"😀\":2,\"z\":null,\"a\":[3,1],\"é\":\"é\",\"\":1}");
        assertEquals("{\"a\":[3,1],\"z\":null,\"é\":\"é\",\"\":1,\"😀\":2}", TaskCenterJson.canonical(tree));
        assertNotEquals(TaskCenterJson.hash(JSON.parse("{\"x\":null}")), TaskCenterJson.hash(new JSONObject()));
        assertThrows(ServiceException.class, () -> TaskCenterJson.canonical(JSON.parse("{\"x\":9007199254740992}")));
        assertThrows(ServiceException.class, () -> TaskCenterJson.canonical(JSON.parse("{\"x\":0.5}")));
        assertThrows(ServiceException.class, () -> TaskCenterJson.canonical(JSON.parse("{\"x\":-9223372036854775808}")));
        assertThrows(ServiceException.class, () -> TaskCenterJson.canonical(JSONObject.of("x", "\ud800")));
    }
    @Test void typedHttpSpecsKeepAbsentAndExplicitNullForTheFrozenHash() throws Exception {
        String json = "{\"schemaVersion\":\"task-center/v1\",\"operationKey\":\"test\",\"origin\":\"WEB_FUNCTION\",\"spec\":{\"type\":\"adhoc\",\"taskType\":\"ADHOC\",\"parameters\":{},\"requirements\":null,\"deliverables\":[{\"key\":\"x\",\"kind\":\"FILE\",\"role\":\"REPORT\",\"format\":\"json\"}]}}";
        var request = new ObjectMapper().readValue(json, TaskCenterModels.Submit.class);
        assertEquals(JSON.parseObject(json).getJSONObject("spec"), request.spec().raw());
        assertEquals(TaskCenterJson.hash(JSON.parseObject(json).getJSONObject("spec")), TaskCenterJson.hash(TaskCenterTaskService.safe(request).get("spec")));
        assertFalse(new ObjectMapper().writeValueAsString(request.spec()).contains("\"raw\""));
    }
}
