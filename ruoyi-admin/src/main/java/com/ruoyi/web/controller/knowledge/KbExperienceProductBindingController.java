package com.ruoyi.web.controller.knowledge;

import com.ruoyi.common.annotation.Log;
import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.core.page.TableDataInfo;
import com.ruoyi.common.enums.BusinessType;
import com.ruoyi.knowledge.layout.KbExperienceProductBindingService;
import com.ruoyi.knowledge.layout.KbExperienceProductBindingService.Change;
import com.ruoyi.knowledge.layout.KbExperienceProductBindingService.Row;
import com.ruoyi.knowledge.layout.KbExperienceProductBindingService.State;
import com.ruoyi.web.core.docs.CoreApi;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/knowledge/experiences/{id}/products")
public class KbExperienceProductBindingController extends BaseController {
    private final KbExperienceProductBindingService service;

    public KbExperienceProductBindingController(KbExperienceProductBindingService service) {
        this.service = service;
    }

    @GetMapping
    @PreAuthorize("@ss.hasPermi('knowledge:experience:query') and @ss.hasPermi('knowledge:product:query')")
    @CoreApi(value="experience.products", response=Row.class, shape=CoreApi.Shape.PAGE, published=false,
            queryFields={"templateVersionId", "keyword", "pageNum", "pageSize"})
    public TableDataInfo list(@PathVariable long id, @RequestParam(required=false) Long templateVersionId,
            @RequestParam(required=false) String keyword, @RequestParam(defaultValue="1") int pageNum,
            @RequestParam(defaultValue="20") int pageSize) {
        var page = service.list(id, templateVersionId, keyword, pageNum, pageSize);
        TableDataInfo response = getDataTable(page.rows());
        response.setTotal(page.total());
        return response;
    }

    @GetMapping("/{productId}")
    @PreAuthorize("@ss.hasPermi('knowledge:experience:query') and @ss.hasPermi('knowledge:product:query')")
    @CoreApi(value="experience.productBinding", response=State.class, published=false)
    public AjaxResult read(@PathVariable long id, @PathVariable long productId) {
        return success(service.state(id, productId));
    }

    @PutMapping("/{productId}")
    @PreAuthorize("@ss.hasPermi('knowledge:experience:edit') and @ss.hasPermi('knowledge:product:query')")
    @Log(title="模板成品绑定", businessType=BusinessType.UPDATE)
    @CoreApi(value="experience.putProductBinding", response=State.class, published=false)
    public AjaxResult update(@PathVariable long id, @PathVariable long productId, @RequestBody Change change) {
        return success(service.change(id, productId, change, getUsername()));
    }
}
