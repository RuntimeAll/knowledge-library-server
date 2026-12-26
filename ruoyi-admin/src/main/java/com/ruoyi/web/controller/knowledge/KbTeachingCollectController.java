package com.ruoyi.web.controller.knowledge;

import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.knowledge.solution.TeachingCollector;
import com.ruoyi.knowledge.solution.TeachingReceipt.Request;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import static com.ruoyi.knowledge.solution.SolutionContract.valid;

/** Internal only. One receipt per request; preview cannot create a method, solution or alias. */
@RestController
@RequestMapping("/knowledge/question/teaching")
@Profile({"task-center-local", "knowledge-v2"})
public class KbTeachingCollectController {
    private final TeachingCollector collector;

    public KbTeachingCollectController(TeachingCollector collector) {
        this.collector = collector;
    }

    @PreAuthorize("@ss.hasPermi('knowledge:question:query') and @ss.hasPermi('knowledge:question:edit') "
            + "and @ss.hasPermi('knowledge:question:approve')")
    @PostMapping("/collect")
    public AjaxResult collect(@RequestBody JsonNode input) {
        return AjaxResult.success(collector.collect(parse(input)));
    }

    static Request parse(JsonNode input) {
        valid(input != null && input.isObject() && input.size() == 7 && input.path("preview").isBoolean());
        for (String field : List.of("questionId", "rowVersion", "contentRevisionId", "contentHash",
                "solutionJson", "comparisonJson")) { valid(input.path(field).isString()); }
        return new Request(input.path("questionId").asString(), input.path("rowVersion").asString(),
                input.path("contentRevisionId").asString(), input.path("contentHash").asString(),
                input.path("solutionJson").asString(), input.path("comparisonJson").asString(),
                input.path("preview").asBoolean());
    }
}
