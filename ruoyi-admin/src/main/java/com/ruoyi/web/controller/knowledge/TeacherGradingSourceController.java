package com.ruoyi.web.controller.knowledge;

import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.knowledge.teachergrading.TeacherGradingSourceModels.Source;
import com.ruoyi.knowledge.teachergrading.TeacherGradingSourceModels.SourcePage;
import com.ruoyi.knowledge.teachergrading.TeacherGradingSources;
import com.ruoyi.web.core.docs.CoreApi;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestController
@RequestMapping("/knowledge/teacher-grading")
@PreAuthorize(TeacherGradingSources.PERMISSION)
public class TeacherGradingSourceController extends BaseController {
    private final TeacherGradingSources sources;

    public TeacherGradingSourceController(TeacherGradingSources sources) {
        this.sources = sources;
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public AjaxResult malformedRequest() {
        return AjaxResult.error(400, "批改来源分页参数无效");
    }

    @GetMapping("/sources")
    @CoreApi(value = "teacherGrading.sources", response = Source.class, published = false,
            shape = CoreApi.Shape.PAGE, queryFields = {"pageNum", "pageSize"})
    public SourcePage sources(@RequestParam(defaultValue = "1") int pageNum,
            @RequestParam(defaultValue = "20") int pageSize) {
        return sources.list(pageNum, pageSize);
    }
}
