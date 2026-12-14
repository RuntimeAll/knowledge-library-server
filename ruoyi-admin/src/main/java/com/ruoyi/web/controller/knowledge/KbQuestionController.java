package com.ruoyi.web.controller.knowledge;

import com.ruoyi.common.annotation.Log;
import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.core.page.TableDataInfo;
import com.ruoyi.common.enums.BusinessType;
import com.ruoyi.knowledge.domain.KbQuestion;
import com.ruoyi.knowledge.dto.KbQuestionQuery;
import com.ruoyi.knowledge.service.IKbQuestionService;
import com.ruoyi.knowledge.service.IKbSourceService;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 题库的管理接口。正文导入和文件流量使用独立接口。 */
@RestController
@RequestMapping("/knowledge/question")
public class KbQuestionController extends BaseController {
    private final IKbQuestionService service;
    private final IKbSourceService sourceService;
    private final tools.jackson.databind.json.JsonMapper json;
    private static final java.util.Set<String> DIFFICULTY_FIELDS =
            java.util.Set.of("id", "rowVersion", "difficulty", "difficultyCoefficient", "remark");

    public KbQuestionController(IKbQuestionService service, IKbSourceService sourceService, tools.jackson.databind.json.JsonMapper json) {
        this.service = service;
        this.sourceService = sourceService;
        this.json = json;
    }

    @PreAuthorize("@ss.hasPermi('knowledge:question:list')")
    @GetMapping("/list")
    @com.ruoyi.web.core.docs.CoreApi(value = "question.list", response = com.ruoyi.knowledge.domain.KbQuestion.class, shape = com.ruoyi.web.core.docs.CoreApi.Shape.PAGE, queryFields = {"purpose", "excludeDeleted", "ids", "pageNum", "pageSize", "title", "query", "matchMode", "kpId", "expand", "hasImage", "status", "subject", "contentKind", "layoutMode", "unitKind", "paginationMode", "outlineId", "outlineNodeId", "chapterMatch", "stage", "grade", "term", "textbookVersion", "questionType", "difficulty", "difficultyLevels", "methodCode", "methodRole", "creationKind", "sourceId", "verifiedOnly", "wrongOnly", "wrongSourceId", "examSourceId", "examPurpose", "examYear", "examRegionCode", "examRegionDescendants", "relationshipIssue"})
    public QuestionPage list(KbQuestionQuery query) {
        query.validatePage();
        service.prepareQuery(query);
        com.github.pagehelper.PageHelper.startPage(query.getPageNum(), query.getPageSize()).setReasonable(false);
        try {
            TableDataInfo page = getDataTable(service.list(query));
            return new QuestionPage(page.getRows(), page.getTotal(), page.getCode(), page.getMsg(),
                    query.isTextbookFiltered());
        } finally {
            com.github.pagehelper.PageHelper.clearPage();
        }
    }

    public record QuestionPage(java.util.List<?> rows, long total, int code, String msg,
            boolean textbookFiltersApplied) {
    }

    @PreAuthorize("@ss.hasPermi('knowledge:question:query')")
    @GetMapping("/{id}")
    @com.ruoyi.web.core.docs.CoreApi(value = "question.get", response = com.ruoyi.knowledge.domain.KbQuestion.class)
    public AjaxResult get(@PathVariable Long id,
                          @RequestParam(name = "includeRecord", defaultValue = "false") boolean includeRecord) {
        KbQuestion question = service.get(id);
        if (includeRecord) {
            question.includeReadRecord();
            service.includeChapterNames(question);
        }
        return success(question);
    }

    @PreAuthorize("@ss.hasPermi('knowledge:question:edit')")
    @Log(title = "题库", businessType = BusinessType.UPDATE)
    @PutMapping(consumes = {"application/json", "application/*+json"})
    @com.ruoyi.web.core.docs.CoreApi(value = "question.updateMetadata", response = com.ruoyi.knowledge.domain.KbQuestion.class, published = false)
    public AjaxResult update(@RequestBody byte[] body) {
        tools.jackson.databind.JsonNode payload;
        KbQuestion data;
        try {
            payload = json.reader().with(tools.jackson.databind.DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                    .with(tools.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(body);
            if (payload == null || !payload.isObject())
                throw new com.ruoyi.common.exception.ServiceException("题目修订须为 JSON 对象", 400);
            if (payload.hasNonNull("difficultyCoefficient") && !payload.get("difficultyCoefficient").isNumber())
                throw new com.ruoyi.common.exception.ServiceException("difficultyCoefficient 须为 0 至 1 的数值", 400);
            data = json.treeToValue(payload, KbQuestion.class);
        } catch (tools.jackson.core.JacksonException invalid) {
            throw new com.ruoyi.common.exception.ServiceException("题目修订字段格式无效", 400);
        }
        data.setUpdateBy(getUsername());
        if (payload.has("difficultyCoefficient") && DIFFICULTY_FIELDS.containsAll(payload.propertyNames()))
            return success(service.updateDifficultyMetadata(data, payload.has("remark")));
        return success(service.updateMetadata(data));
    }

    @PreAuthorize("@ss.hasPermi('knowledge:question:remove')")
    @Log(title = "题库", businessType = BusinessType.DELETE)
    @DeleteMapping("/{ids}")
    @com.ruoyi.web.core.docs.CoreApi(value = "question.deleteLegacy", response = Void.class, published = false)
    public AjaxResult delete(@PathVariable Long[] ids) {
        service.delete(ids);
        return success();
    }

    @PreAuthorize("@ss.hasPermi('knowledge:question:query')")
    @GetMapping("/{id}/occurrences")
    @com.ruoyi.web.core.docs.CoreApi(value = "question.occurrences", response = com.ruoyi.knowledge.domain.KbOccurrence.class, published = false, shape = com.ruoyi.web.core.docs.CoreApi.Shape.ARRAY)
    public AjaxResult occurrences(@PathVariable Long id) {
        return success(sourceService.occurrences(id, null));
    }

    @PreAuthorize("@ss.hasPermi('knowledge:question:query')")
    @GetMapping("/{id}/lineage")
    @com.ruoyi.web.core.docs.CoreApi(value = "question.lineage", response = com.ruoyi.knowledge.dto.KbLineage.class, published = false)
    public AjaxResult lineage(@PathVariable Long id) {
        return success(service.lineage(id));
    }
}
