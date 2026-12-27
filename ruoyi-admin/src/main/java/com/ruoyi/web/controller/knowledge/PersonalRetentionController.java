package com.ruoyi.web.controller.knowledge;

import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Receipt;
import com.ruoyi.knowledge.personallibrary.PersonalLibraryService;
import com.ruoyi.knowledge.personallibrary.PersonalRetention.Report;
import com.ruoyi.knowledge.personallibrary.PersonalRetention.Request;
import com.ruoyi.web.core.docs.CoreApi;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/knowledge/personal-library")
@PreAuthorize("@ss.hasPermi('knowledge:question:list')")
public class PersonalRetentionController {
    private final PersonalLibraryService service;
    public PersonalRetentionController(PersonalLibraryService service) { this.service = service; }

    @GetMapping("/retention")
    @CoreApi(value="personalLibrary.retentionReport",response=Report.class,published=false,queryFields={"spaceId","itemId"})
    public AjaxResult report(@RequestParam String spaceId, @RequestParam String itemId) {
        return AjaxResult.success(service.retention(spaceId,itemId));
    }

    @PostMapping("/retention")
    @CoreApi(value="personalLibrary.retention",response=Receipt.class,published=false)
    public AjaxResult apply(@RequestBody Request body) {
        return AjaxResult.success(service.transact("retention",null,body));
    }
}
