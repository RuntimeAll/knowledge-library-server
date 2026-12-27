package com.ruoyi.web.controller.knowledge;

import com.ruoyi.common.annotation.Log;
import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.enums.BusinessType;
import com.ruoyi.knowledge.personalstudent.PersonalStudentModels.Archive;
import com.ruoyi.knowledge.personalstudent.PersonalStudentModels.Edit;
import com.ruoyi.knowledge.personalstudent.PersonalStudentModels.Page;
import com.ruoyi.knowledge.personalstudent.PersonalStudentModels.View;
import com.ruoyi.knowledge.personalstudent.PersonalStudentService;
import com.ruoyi.web.core.docs.CoreApi;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestController
@RequestMapping("/knowledge/personal-student")
@PreAuthorize("@ss.hasPermi('knowledge:question:list')")
public class PersonalStudentController extends BaseController {
    private final PersonalStudentService service;

    public PersonalStudentController(PersonalStudentService service) {
        this.service = service;
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class})
    public AjaxResult malformedRequest() {
        return AjaxResult.error(400, "学生档案请求格式无效");
    }

    @GetMapping("/list")
    @CoreApi(value = "personalStudent.list", response = View.class, published = false, shape = CoreApi.Shape.PAGE,
            queryFields = {"pageNum", "pageSize", "q", "archived"})
    public Page list(@RequestParam(defaultValue = "1") int pageNum, @RequestParam(defaultValue = "20") int pageSize,
            @RequestParam(required = false) String q, @RequestParam(defaultValue = "false") boolean archived) {
        return service.list(pageNum, pageSize, q, archived);
    }

    @GetMapping("/{studentId}")
    @CoreApi(value = "personalStudent.get", response = View.class, published = false)
    public AjaxResult get(@PathVariable long studentId) {
        return success(service.get(studentId));
    }

    @PostMapping
    @Log(title = "创建个人学生档案", businessType = BusinessType.INSERT, isSaveRequestData = false, isSaveResponseData = false)
    @CoreApi(value = "personalStudent.create", response = View.class, published = false)
    public AjaxResult create(@RequestBody(required = false) Edit edit) {
        return success(service.create(edit));
    }

    @PutMapping("/{studentId}")
    @Log(title = "修改个人学生档案", businessType = BusinessType.UPDATE, isSaveRequestData = false, isSaveResponseData = false)
    @CoreApi(value = "personalStudent.update", response = View.class, published = false)
    public AjaxResult update(@PathVariable long studentId, @RequestBody(required = false) Edit edit) {
        return success(service.update(studentId, edit));
    }

    @PutMapping("/{studentId}/archive")
    @Log(title = "切换个人学生归档状态", businessType = BusinessType.UPDATE, isSaveRequestData = false,
            isSaveResponseData = false)
    @CoreApi(value = "personalStudent.archive", response = View.class, published = false)
    public AjaxResult archive(@PathVariable long studentId, @RequestBody(required = false) Archive archive) {
        return success(service.archive(studentId, archive));
    }
}
