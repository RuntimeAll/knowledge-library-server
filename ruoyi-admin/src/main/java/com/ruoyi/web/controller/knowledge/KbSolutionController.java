package com.ruoyi.web.controller.knowledge;

import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.SecurityUtils;
import com.ruoyi.knowledge.solution.RevisionImpact;
import com.ruoyi.knowledge.solution.SolutionContract.Actor;
import com.ruoyi.knowledge.solution.SolutionContract.Pin;
import com.ruoyi.knowledge.solution.SolutionContract.Review;
import com.ruoyi.knowledge.solution.SolutionContract.Save;
import com.ruoyi.knowledge.solution.SolutionService;
import java.util.List;
import java.util.Set;
import org.springframework.context.annotation.Profile;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static com.ruoyi.knowledge.solution.SolutionContract.valid;

@RestController
@RequestMapping("/knowledge/question")
@Profile({"task-center-local","knowledge-v2"})
public class KbSolutionController {
    private static final String READ = "@ss.hasPermi('knowledge:question:query')";
    private static final String EDIT = "knowledge:question:edit";
    private static final String APPROVE = "knowledge:question:approve";
    private static final Set<String> PIN = Set.of("rowVersion", "contentRevisionId", "contentHash",
            "partKey", "requiresPartKeys");
    private static final Set<String> PAGE = Set.of("kind", "pageNum", "pageSize");
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT).build();
    private final SolutionService solutions;
    private final RevisionImpact impacts;

    public KbSolutionController(SolutionService solutions, RevisionImpact impacts) {
        this.solutions = solutions;
        this.impacts = impacts;
    }

    @PreAuthorize(READ)
    @GetMapping("/{id}/solutions")
    public AjaxResult solutions(@PathVariable Long id, @RequestParam MultiValueMap<String, String> query) {
        return AjaxResult.success(solutions.read(id, pin(id, query, false), actor()));
    }

    @PreAuthorize(READ + " and @ss.hasPermi('" + EDIT + "')")
    @PostMapping("/{id}/solutions")
    public AjaxResult save(@PathVariable Long id, @RequestBody JsonNode input) {
        return AjaxResult.success(solutions.save(id, parse(input, Save.class), actor()));
    }

    @PreAuthorize(READ + " and @ss.hasPermi('" + APPROVE + "')")
    @PostMapping("/{id}/solutions/{solutionId}/review")
    public AjaxResult review(@PathVariable Long id, @PathVariable Long solutionId, @RequestBody JsonNode input) {
        return AjaxResult.success(solutions.review(id, solutionId, parse(input, Review.class), actor()));
    }

    @PreAuthorize(READ)
    @GetMapping("/{id}/impact")
    public AjaxResult impact(@PathVariable Long id, @RequestParam MultiValueMap<String, String> query) {
        Pin pin = pin(id, query, true);
        String kind = query.getFirst("kind");
        valid(kind != null);
        boolean permitted = switch (kind) {
            case "CHILD" -> true;
            case "PAPER" -> SecurityUtils.hasPermi("knowledge:material:query");
            case "RENDER" -> SecurityUtils.hasPermi("knowledge:render:query");
            case "PRODUCT" -> SecurityUtils.hasPermi("knowledge:product:query");
            default -> throw new ServiceException("请选择有效的追溯类别", 400);
        };
        return AjaxResult.success(impacts.read(id, pin, kind, page(query.getFirst("pageNum"), 1),
                page(query.getFirst("pageSize"), 20), actor(), permitted));
    }

    static Pin pin(long id, MultiValueMap<String, String> query, boolean impact) {
        query.forEach((key, values) -> valid(values.size() == 1 && (PIN.contains(key) || impact && PAGE.contains(key))));
        String raw = query.getFirst("requiresPartKeys");
        var pin = new Pin(Long.toString(id), query.getFirst("rowVersion"), query.getFirst("contentRevisionId"),
                query.getFirst("contentHash"), query.getFirst("partKey"),
                raw == null || raw.isEmpty() ? List.of() : List.of(raw.split(",", -1)));
        pin.validate(id);
        return pin;
    }

    private static int page(String value, int fallback) {
        if (value == null) { return fallback; }
        valid(value.matches("[1-9][0-9]{0,4}"));
        return Integer.parseInt(value);
    }

    private static Actor actor() {
        long id = SecurityUtils.getUserId();
        return new Actor(id, SecurityUtils.getUsername(), SecurityUtils.hasPermi(EDIT),
                SecurityUtils.hasPermi(APPROVE), SecurityUtils.isAdmin(id));
    }

    static <T> T parse(JsonNode input, Class<T> type) {
        var pin = input.path("pin");
        for (String field : List.of("questionId", "rowVersion", "contentRevisionId", "contentHash", "partKey")) {
            valid(pin.path(field).isString());
        }
        valid(input.path("expectedSolutionVersion").isIntegralNumber());
        if (type == Save.class) {
            for (var method : input.path("methods")) {
                valid(method.path("methodId").isString() && method.path("definitionVersion").isIntegralNumber());
            }
        }
        try { return JSON.treeToValue(input, type); }
        catch (JacksonException e) { throw new ServiceException("解答请求字段不符合契约", 400); }
    }
}
