package com.ruoyi.knowledge.taskcenter;

import com.alibaba.fastjson2.JSONObject;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ruoyi.common.exception.ServiceException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TaskCenterVariantSelectionTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final Map<String, String> parent = Map.of("questionId", "5349", "rowVersion", "1",
            "stemHash", "1".repeat(64), "contentHash", "2".repeat(64), "occurrenceId", "5267");

    @Test
    void acceptsActualJacksonBoundWebSelection() throws Exception {
        var spec = mapper.readValue(mapper.writeValueAsBytes(Map.of("type", "skill", "taskType", "VARIANT",
                "approvedVariantSelection", List.of(parent))), TaskCenterModels.Spec.class);
        assertTrue(TaskCenterVariantSelection.present(spec));
    }

    @Test
    void rejectsDuplicateMalformedAndWrongTypeSelections() {
        for (Object bad : List.of(List.of(parent, parent), List.of(123), List.of(Map.of("questionId", 5349)))) {
            var spec = TaskCenterModels.Spec.fromJson(JSONObject.of("taskType", "VARIANT", "approvedVariantSelection", bad));
            assertThrows(ServiceException.class, () -> TaskCenterVariantSelection.present(spec));
        }
        var other = TaskCenterModels.Spec.fromJson(JSONObject.of("taskType", "PRACTICE", "approvedVariantSelection", List.of(parent)));
        assertThrows(ServiceException.class, () -> TaskCenterVariantSelection.present(other));
    }
}
