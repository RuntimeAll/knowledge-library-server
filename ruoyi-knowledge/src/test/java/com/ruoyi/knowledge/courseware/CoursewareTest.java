package com.ruoyi.knowledge.courseware;

import static com.ruoyi.knowledge.courseware.Courseware.*;
import static org.junit.jupiter.api.Assertions.*;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.core.domain.entity.SysUser;
import com.ruoyi.common.core.domain.model.LoginUser;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.mock.web.MockMultipartFile;

class CoursewareTest {
    private static final Folder ROOT = new Folder("1",null,"科学",0,null);
    private static final Folder LEAF = new Folder("2","1","七年级",1,null);
    private static final Folder HIDDEN = new Folder("3",null,"未公开",2,null);
    private static MockMultipartFile file(String name,String value) {
        return new MockMultipartFile("file",name,"text/html",value.getBytes(StandardCharsets.UTF_8));
    }
    @Test void publicCannotRequestDrafts() {
        var q=new Query(null,"  水  ",null,1,20,null,false);
        var result=CoursewareService.validate(q,false);
        assertEquals(true,result.isPublic());assertEquals("水",result.q());
        assertEquals("newest",result.sort());
        assertEquals(false,CoursewareService.validate(q,true).isPublic());
    }
    @Test void pageBoundsAndOrdering() {
        for (var q:List.of(new Query(null,null,"newest",1,101,null,null),
            new Query(null,null,"oldest",0,12,null,null),new Query(null,null,"title;",1,12,null,null),
            new Query(null,null,"name",1,12,"JPG",null))) {
            assertEquals(400,assertThrows(ServiceException.class,()->CoursewareService.validate(q,true)).getCode());
        }
    }
    @Test void adminIdentityIsNotAPermission() {
        try {
            for (long uid:List.of(2L,1L)) {
                var login=new LoginUser(uid,1L,new SysUser(),Set.of("*:*:*","knowledge:product:edit"));
                SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(login,null,List.of()));
                if (uid==1L) { assertDoesNotThrow(Courseware::admin); }
                else { assertEquals(403,assertThrows(ServiceException.class,Courseware::admin).getCode()); }
            }
        } finally { SecurityContextHolder.clearContext(); }
    }
    @Test void publicTreeShowsPublishedAncestorsOnly() {
        var tree=new CoursewareFolders(List.of(ROOT,LEAF,HIDDEN));
        tree.restrictTo(List.of("2"));
        assertEquals(List.of(ROOT,LEAF),tree.all());
        assertEquals(Set.of("1","2"),tree.subtree("1"));
        assertEquals("科学/七年级/",tree.path("2"));
        assertThrows(ServiceException.class,()->tree.subtree("3"));
    }
    @Test void disallowLoopsAndReuseDirectory() {
        var tree=new CoursewareFolders(List.of(ROOT,LEAF));
        assertThrows(ServiceException.class,()->tree.change(new FolderCommand("1","2","科学",null,null),null));
        assertSame(LEAF,tree.change(new FolderCommand(null,"1","七年级",null,null),null));
    }
    @Test void strictLegacyPath() {
        for (var path:List.of("https://x/a.html","../a.html","/a.html","a\\b.html","a//b.html","a.html?q=1","a.jpg")) {
            assertThrows(ServiceException.class,()->CoursewareService.legacy(path));
        }
        assertEquals("科学/影子.html",CoursewareService.legacy("科学/影子.html"));
    }
    @Test void distinguishDependencies() {
        assertTrue(CoursewareStorage.inspect(file("a.html","<html>1</html>"),false).offline());
        for (var html:List.of("<script src='js/app.js'></script>","<img src=\"https://example.org/png\">",
                "<script>fetch('data.json')</script>","<style>body{background:url(image.jpg)}</style>")) {
            assertFalse(CoursewareStorage.inspect(file("a.html",html),false).offline());
        }
        assertEquals("application/pdf",CoursewareStorage.inspect(file("d.pdf","%PDF-1.4"),false).mime());
    }
    @Test void refuseDisguisedUpload() {
        assertThrows(ServiceException.class,()->CoursewareStorage.inspect(file("a.pdf","<script>"),false));
        assertThrows(ServiceException.class,()->CoursewareStorage.inspect(file("a.png","<script>"),true));
        assertThrows(ServiceException.class,()->CoursewareStorage.inspect(file("a.js","<script>"),false));
        assertThrows(ServiceException.class,()->CoursewareStorage.inspect(file("a.html",""),false));
    }
}
