package com.ruoyi.web.controller.knowledge;

import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.knowledge.courseware.Courseware.*;
import com.ruoyi.knowledge.courseware.CoursewareService;
import com.ruoyi.web.core.docs.CoreApi;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/knowledge/courseware")
@PreAuthorize("T(com.ruoyi.common.utils.SecurityUtils).isAdmin()")
public class CoursewareController {
    private final CoursewareService service;
    public CoursewareController(CoursewareService service) { this.service=service; }

    @GetMapping("/list")
    @CoreApi(value="courseware.manageList",response=Page.class,published=false,
        queryFields={"folderId","q","sort","pageNum","pageSize","format","isPublic"})
    public AjaxResult list(@RequestParam(required=false) String folderId,@RequestParam(required=false) String q,
            @RequestParam(defaultValue="newest") String sort,@RequestParam(defaultValue="1") int pageNum,
            @RequestParam(defaultValue="24") int pageSize,@RequestParam(required=false) String format,
            @RequestParam(required=false) Boolean isPublic) {
        return AjaxResult.success(service.list(new Query(folderId,q,sort,pageNum,pageSize,format,isPublic),true));
    }
    @PostMapping(value="/upload",consumes="multipart/form-data")
    @CoreApi(value="courseware.upload",response=Row.class,published=false)
    public AjaxResult upload(@RequestParam("file") MultipartFile file,@RequestParam String title,
            @RequestParam(required=false) String folderId,@RequestParam(required=false) String workId,
            @RequestParam(required=false) String keywords,@RequestParam(required=false) String legacyPath,
            @RequestParam(required=false) String onlineUrl,@RequestParam(required=false) String expectedSha256,
            @RequestParam(value="cover",required=false) MultipartFile cover) {
        return AjaxResult.success(service.upload(new Upload(workId,title,folderId,keywords,legacyPath,onlineUrl,expectedSha256),file,cover));
    }
    @PostMapping("/update")
    @CoreApi(value="courseware.update",response=Row.class,published=false)
    public AjaxResult update(@RequestBody Update data) { return AjaxResult.success(service.update(data)); }
    @PostMapping("/folder")
    @CoreApi(value="courseware.folder",response=Folder.class,published=false)
    public AjaxResult folder(@RequestBody FolderCommand data) { return AjaxResult.success(service.folder(data)); }
}
