package com.ruoyi.web.controller.knowledge;

import com.ruoyi.common.annotation.Anonymous;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.courseware.Courseware.*;
import com.ruoyi.knowledge.courseware.CoursewareService;
import com.ruoyi.web.core.docs.CoreApi;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.util.UriUtils;

@RestController
@RequestMapping("/public/courseware")
public class PublicCoursewareController {
    private final CoursewareService service;
    public PublicCoursewareController(CoursewareService service) { this.service=service; }

    @Anonymous
    @GetMapping("/list")
    @CoreApi(value="courseware.list",response=Page.class,published=false,anonymous=true,
        queryFields={"folderId","q","sort","pageNum","pageSize","format"})
    public AjaxResult list(@RequestParam(required=false) String folderId,@RequestParam(required=false) String q,
            @RequestParam(defaultValue="newest") String sort,@RequestParam(defaultValue="1") int pageNum,
            @RequestParam(defaultValue="24") int pageSize,@RequestParam(required=false) String format,
            HttpServletResponse response) {
        headers(response);
        return AjaxResult.success(service.list(new Query(folderId,q,sort,pageNum,pageSize,format,true),false));
    }
    @Anonymous
    @GetMapping("/{workId}")
    @CoreApi(value="courseware.detail",response=Row.class,published=false,anonymous=true)
    public AjaxResult get(@PathVariable String workId,HttpServletResponse response) {
        headers(response);
        return AjaxResult.success(service.detail(workId));
    }
    @Anonymous
    @GetMapping("/{workId}/file")
    @CoreApi(value="courseware.file",response=byte[].class,shape=CoreApi.Shape.BINARY,published=false,anonymous=true,mediaType="application/octet-stream")
    public void file(@PathVariable String workId,HttpServletResponse response) throws IOException {
        stream(workId,false,response);
    }
    @Anonymous
    @GetMapping("/{workId}/cover")
    @CoreApi(value="courseware.cover",response=byte[].class,shape=CoreApi.Shape.BINARY,published=false,anonymous=true,mediaType="application/octet-stream")
    public void cover(@PathVariable String workId,HttpServletResponse response) throws IOException {
        stream(workId,true,response);
    }

    @Anonymous
    @GetMapping("/legacy/**")
    @CoreApi(value="courseware.legacy",response=String.class,published=false,anonymous=true)
    public void legacy(HttpServletRequest request,HttpServletResponse response) {
        headers(response);
        String prefix=request.getContextPath()+"/public/courseware/legacy/";
        String uri=request.getRequestURI();
        if (!uri.startsWith(prefix)) { response.setStatus(404);return; }
        String path;
        try { path=UriUtils.decode(uri.substring(prefix.length()),StandardCharsets.UTF_8); }
        catch (IllegalArgumentException ex) { response.setStatus(404);return; }
        String id=service.legacyId(path);
        response.setStatus(302);
        response.setHeader("Location","https://task.jpjia.cn/beike/courseware?id="+UriUtils.encodeQueryParam(id,StandardCharsets.UTF_8));
    }
    @ExceptionHandler(ServiceException.class)
    public AjaxResult missing(ServiceException e,HttpServletResponse response) {
        headers(response);
        int code=Integer.valueOf(400).equals(e.getCode())?400:404;
        response.setStatus(code);
        return AjaxResult.error(code,code==400?"课件参数无效":"课件不可用");
    }

    private static void headers(HttpServletResponse response) {
        response.setHeader("X-Content-Type-Options","nosniff");
        response.setHeader("Cache-Control","no-store");
        response.setHeader("Referrer-Policy","no-referrer");
    }
    private void stream(String id,boolean cover,HttpServletResponse response) throws IOException {
        headers(response);
        var file=service.content(id,cover);
        try (var in=file.stream()) {
            String frame="frame-ancestors https://task.jpjia.cn https://www.jpjia.cn";
            String sandbox="sandbox allow-scripts; default-src 'none'; base-uri 'none'; form-action 'none'; " +
                "script-src 'unsafe-inline' https://cdnjs.cloudflare.com; style-src 'unsafe-inline' https://fonts.googleapis.com; " +
                "font-src data: https://fonts.gstatic.com; img-src data: blob:; media-src blob: data:; connect-src 'none'; ";
            boolean html="text/html".equals(file.type());
            response.setHeader("Content-Security-Policy",(html?sandbox:"")+frame);
            response.setHeader("Content-Disposition","inline");
            response.setHeader("Permissions-Policy","camera=(), microphone=(), geolocation=()");
            response.setContentType(html?"text/html;charset=UTF-8":file.type());
            response.setContentLengthLong(file.length());
            in.transferTo(response.getOutputStream());
        }
    }
}
