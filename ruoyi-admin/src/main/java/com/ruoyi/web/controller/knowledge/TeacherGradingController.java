package com.ruoyi.web.controller.knowledge;

import com.ruoyi.common.annotation.Log;
import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.enums.BusinessType;
import com.ruoyi.knowledge.teachergrading.TeacherGradingModels.Detail;
import com.ruoyi.knowledge.teachergrading.TeacherGradingModels.Edit;
import com.ruoyi.knowledge.teachergrading.TeacherGradingModels.Entry;
import com.ruoyi.knowledge.teachergrading.TeacherGradingModels.Page;
import com.ruoyi.knowledge.teachergrading.TeacherGradingModels.Summary;
import com.ruoyi.knowledge.teachergrading.TeacherGradingService;
import com.ruoyi.web.core.docs.CoreApi;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestController
@RequestMapping("/knowledge/teacher-grading")
@PreAuthorize("@ss.hasPermi('knowledge:question:list')")
public class TeacherGradingController extends BaseController {
    private final TeacherGradingService service;

    public TeacherGradingController(TeacherGradingService service) {
        this.service = service;
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class,
            MissingServletRequestParameterException.class})
    public AjaxResult malformedRequest() {
        return AjaxResult.error(400, "批改请求格式无效");
    }

    @GetMapping("/list")
    @CoreApi(value = "teacherGrading.list", response = Entry.class, published = false, shape = CoreApi.Shape.PAGE,
            queryFields = {"pageNum", "pageSize", "studentId", "sourceRef"})
    public Page list(@RequestParam(defaultValue = "1") int pageNum, @RequestParam(defaultValue = "20") int pageSize,
            @RequestParam(required = false) Long studentId, @RequestParam(required = false) String sourceRef) {
        return service.list(pageNum, pageSize, studentId, sourceRef);
    }

    @GetMapping("/{id}")
    @CoreApi(value = "teacherGrading.get", response = Detail.class, published = false, queryFields = {"version"})
    public AjaxResult get(@PathVariable long id, @RequestParam(required = false) Integer version) {
        return success(service.get(id, version));
    }

    @GetMapping("/summary")
    @CoreApi(value = "teacherGrading.summary", response = Summary.class, published = false, queryFields = {"studentId"})
    public AjaxResult summary(@RequestParam long studentId) {
        return success(service.summary(studentId));
    }

    @PostMapping
    @Log(title = "登记学生作答与判分", businessType = BusinessType.INSERT,
            isSaveRequestData = false, isSaveResponseData = false)
    @CoreApi(value = "teacherGrading.save", response = Detail.class, published = false)
    public AjaxResult save(@RequestBody(required = false) Edit edit) {
        return success(service.save(edit));
    }
}
