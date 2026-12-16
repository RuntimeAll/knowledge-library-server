package com.ruoyi.web.controller.knowledge;

import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.knowledge.dto.KbTeacherTextbookDirectory;
import com.ruoyi.knowledge.service.impl.KbTeacherTextbookDirectoryService;
import com.ruoyi.web.core.docs.CoreApi;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/knowledge/question")
public class KbTeacherTextbookDirectoryController extends BaseController {
    private final KbTeacherTextbookDirectoryService service;

    public KbTeacherTextbookDirectoryController(KbTeacherTextbookDirectoryService service) {
        this.service = service;
    }

    @PreAuthorize("@ss.hasPermi('knowledge:question:list')")
    @GetMapping("/textbook-directory")
    @CoreApi(value = "question.textbookDirectory", response = KbTeacherTextbookDirectory.class, published = false,
            queryFields = {"subject", "stage", "textbookVersion", "grade", "term", "outlineId"})
    public AjaxResult textbookDirectory(@RequestParam(name = "subject") String subject,
                                         @RequestParam(name = "stage") String stage,
                                         @RequestParam(name = "textbookVersion", required = false) String textbookVersion,
                                         @RequestParam(name = "grade") String grade,
                                         @RequestParam(name = "term") String term,
                                         @RequestParam(name = "outlineId", required = false) String outlineId) {
        return success(service.get(subject, stage, textbookVersion, grade, term, outlineId));
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public AjaxResult missingTextbookParameter(MissingServletRequestParameterException error) {
        return AjaxResult.error(400, "缺少教材目录查询参数 " + error.getParameterName());
    }
}
