package com.ruoyi.web.controller.knowledge;

import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.knowledge.personallibrary.InboxModels;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Bootstrap;
import com.ruoyi.knowledge.personallibrary.LibraryModels.BootstrapResult;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Changes;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Commit;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Completed;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Companion;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Copy;
import com.ruoyi.knowledge.personallibrary.LibraryModels.FromProduct;
import com.ruoyi.knowledge.personallibrary.LibraryModels.NewDraft;
import com.ruoyi.knowledge.personallibrary.LibraryModels.NewEdition;
import com.ruoyi.knowledge.personallibrary.LibraryModels.NewItem;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Operation;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Outlines;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Part;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Preview;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Receipt;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Revision;
import com.ruoyi.knowledge.personallibrary.LibraryModels.SetAnswers;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Snapshot;
import com.ruoyi.knowledge.personallibrary.LibraryModels.ShelfPage;
import com.ruoyi.knowledge.personallibrary.LibraryModels.SpaceRequest;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Upload;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Usage;
import com.ruoyi.knowledge.personallibrary.PersonalLibraryService;
import com.ruoyi.web.core.docs.CoreApi;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Set;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/knowledge/personal-library")
@PreAuthorize("@ss.hasPermi('knowledge:question:list')")
public class PersonalLibraryController {
    private final PersonalLibraryService service;
    public PersonalLibraryController(PersonalLibraryService service){this.service=service;}

    @PostMapping("/bootstrap")
    @CoreApi(value="personalLibrary.bootstrap",response=BootstrapResult.class,published=false)
    public AjaxResult bootstrap(@RequestBody Bootstrap body){
        return AjaxResult.success(service.bootstrap(body));
    }
    @GetMapping("/manifest")
    @CoreApi(value="personalLibrary.manifest",response=Snapshot.class,published=false,queryFields={"spaceId","deviceId","inboxProtocol"})
    public AjaxResult manifest(@RequestParam String spaceId,@RequestParam(required=false) String deviceId,
                               @RequestParam(defaultValue="0") int inboxProtocol){
        return AjaxResult.success(service.manifest(spaceId, deviceId, false, inboxProtocol));
    }
    @GetMapping("/changes")
    @CoreApi(value="personalLibrary.changes",response=Changes.class,published=false,queryFields={"spaceId","after"})
    public AjaxResult changes(@RequestParam String spaceId,@RequestParam String after){
        return AjaxResult.success(service.changes(spaceId,after));
    }
    @GetMapping("/trash")
    @CoreApi(value="personalLibrary.trash",response=Snapshot.class,published=false,queryFields={"inboxProtocol"})
    public AjaxResult trash(@RequestParam(defaultValue="0") int inboxProtocol) {
        return AjaxResult.success(service.manifest(null, null, true, inboxProtocol));
    }

    @GetMapping("/inbox")
    @CoreApi(value="personalLibrary.inbox",response=InboxModels.Page.class,published=false,
            queryFields={"spaceId","pageNum","pageSize","status","resultId"})
    public AjaxResult inbox(@RequestParam String spaceId, @RequestParam(defaultValue="1") int pageNum,
                            @RequestParam(defaultValue="50") int pageSize,
                            @RequestParam(required=false) String status, @RequestParam(required=false) String resultId) {
        return AjaxResult.success(service.inbox(spaceId, pageNum, pageSize, status, resultId));
    }

    @PostMapping("/inbox")
    @CoreApi(value="personalLibrary.deliver",response=Receipt.class,published=false)
    public AjaxResult deliver(@RequestBody InboxModels.Delivery body) {
        return AjaxResult.success(service.transact("inbox", null, body));
    }

    @PostMapping("/inbox/{deliveryId}/actions")
    @CoreApi(value="personalLibrary.inboxAction",response=Receipt.class,published=false)
    public AjaxResult inboxAction(@PathVariable String deliveryId, @RequestBody InboxModels.Action body) {
        return AjaxResult.success(service.transact("inbox/actions", deliveryId, body));
    }

    @GetMapping("/inbox/{deliveryId}/files/{slot}")
    @CoreApi(value="personalLibrary.inboxFile",response=byte[].class,shape=CoreApi.Shape.BINARY,
            mediaType="application/octet-stream",published=false,queryFields={"spaceId"})
    public void inboxFile(@PathVariable String deliveryId, @PathVariable String slot, @RequestParam String spaceId,
                          HttpServletResponse response) throws IOException {
        stream(service.inboxFile(spaceId, deliveryId, slot), response);
    }
    @GetMapping("/usage")
    @CoreApi(value="personalLibrary.usage",response=Usage.class,published=false)
    public AjaxResult usage(){return AjaxResult.success(service.usage());}
    @GetMapping("/shelf")
    @PreAuthorize("@ss.hasPermi('knowledge:question:list') and @ss.hasPermi('knowledge:product:list')"
            + " and @ss.hasPermi('knowledge:product:query') and @ss.hasPermi('knowledge:asset:download')")
    @CoreApi(value="personalLibrary.shelf",response=ShelfPage.class,published=false,
            queryFields={"pageNum","pageSize","withFacets","q","folderId","resourceType"})
    public AjaxResult shelf(@RequestParam(defaultValue="1") int pageNum, @RequestParam(defaultValue="100") int pageSize,
            @RequestParam(defaultValue="false") boolean withFacets, @RequestParam(defaultValue="") String q,
            @RequestParam(defaultValue="") String folderId, @RequestParam(defaultValue="") String resourceType) {
        if (!withFacets && q.isBlank() && folderId.isBlank() && resourceType.isBlank()) {
            return AjaxResult.success(service.shelf(pageNum, pageSize));
        }
        return AjaxResult.success(service.shelf(pageNum, pageSize, q, folderId, resourceType));
    }
    @GetMapping("/outlines")
    @CoreApi(value="personalLibrary.outlines",response=Outlines.class,published=false,queryFields={"pageNum","pageSize","title"})
    public AjaxResult outlines(@RequestParam(defaultValue="1") int pageNum,@RequestParam(defaultValue="20") int pageSize,
            @RequestParam(required=false) String title){
        return AjaxResult.success(service.outlines(pageNum,pageSize,title));
    }
    @PostMapping("/operations")
    @CoreApi(value="personalLibrary.operation",response=Receipt.class,published=false)
    public AjaxResult operations(@RequestBody Operation body){
        return AjaxResult.success(service.transact("operations",null,body));
    }
    @PostMapping("/bundles")
    @CoreApi(value="personalLibrary.bundles",response=Receipt.class,published=false)
    public AjaxResult bundles(@RequestBody com.ruoyi.knowledge.personallibrary.PersonalBundles.Bundle body){
        return AjaxResult.success(service.transact("bundles",null,body));
    }
    @PostMapping("/items")
    @CoreApi(value="personalLibrary.items",response=Receipt.class,published=false)
    public AjaxResult items(@RequestBody NewItem body){
        return AjaxResult.success(service.transact("items",null,body));
    }
    @PostMapping("/items/{itemId}/editions")
    @CoreApi(value="personalLibrary.newEdition",response=Receipt.class,published=false)
    public AjaxResult newEdition(@PathVariable String itemId,@RequestBody NewEdition body){
        return AjaxResult.success(service.transact("items/editions",itemId,body));
    }
    @PostMapping("/items/copy")
    @CoreApi(value="personalLibrary.copy",response=Receipt.class,published=false)
    public AjaxResult copy(@RequestBody Copy body){
        return AjaxResult.success(service.transact("items/copy",null,body));
    }
    @PostMapping("/editions/{edition}/companion")
    @CoreApi(value="personalLibrary.companion",response=Receipt.class,published=false)
    public AjaxResult companion(@PathVariable String edition,@RequestBody Companion body){
        return AjaxResult.success(service.transact("companion",edition,body));
    }
    @PostMapping("/editions/{edition}/answers")
    @CoreApi(value="personalLibrary.answers",response=Receipt.class,published=false)
    public AjaxResult answers(@PathVariable String edition,@RequestBody SetAnswers body){
        return AjaxResult.success(service.transact("answers",edition,body));
    }
    @PostMapping("/items/from-product")
    @PreAuthorize("@ss.hasPermi('knowledge:question:list') and @ss.hasPermi('knowledge:product:query') and @ss.hasPermi('knowledge:asset:download')")
    @CoreApi(value="personalLibrary.products",response=Receipt.class,published=false)
    public AjaxResult product(@RequestBody FromProduct body){
        return AjaxResult.success(service.transact("items/from-product",null,body));
    }
    @PostMapping("/drafts")
    @CoreApi(value="personalLibrary.draft",response=Receipt.class,published=false)
    public AjaxResult draft(@RequestBody NewDraft body){
        return AjaxResult.success(service.transact("drafts",null,body));
    }
    @PostMapping("/drafts/{id}/revisions")
    @CoreApi(value="personalLibrary.revisions",response=Receipt.class,published=false)
    public AjaxResult commit(@PathVariable String id,@RequestBody Commit body){
        return AjaxResult.success(service.transact("revisions",id,body));
    }
    @GetMapping("/drafts/{id}/revisions/{rev}")
    @CoreApi(value="personalLibrary.revision",response=Revision.class,published=false)
    public AjaxResult get(@PathVariable String id,@PathVariable String rev){return AjaxResult.success(service.revision(id,rev));}
    @PutMapping("/drafts/{id}/revisions/{rev}/preview")
    @CoreApi(value="personalLibrary.preview",response=Receipt.class,published=false)
    public AjaxResult attachPreview(@PathVariable String id,@PathVariable String rev,@RequestBody Preview data){
        return AjaxResult.success(service.attachPreview(id,rev,data));
    }
    @PostMapping("/uploads")
    @CoreApi(value="personalLibrary.upload",response=Receipt.class,published=false)
    public AjaxResult upload(@RequestBody Upload body){return AjaxResult.success(service.transact("uploads",null,body));}
    @PutMapping("/uploads/{id}/parts/{n}")
    @CoreApi(value="personalLibrary.part",response=Part.class,published=false)
    public AjaxResult put(@PathVariable String id,@PathVariable int n,HttpServletRequest request) throws IOException {
        return AjaxResult.success(service.part(id,n,request.getInputStream().readNBytes(1048577)));
    }
    @PostMapping("/uploads/{id}/complete")
    @CoreApi(value="personalLibrary.complete",response=Completed.class,published=false)
    public AjaxResult complete(@PathVariable String id,@RequestBody SpaceRequest body){
        return AjaxResult.success(service.complete(id,body));
    }
    @GetMapping("/files/{blob}")
    @CoreApi(value="personalLibrary.download",response=byte[].class,shape=CoreApi.Shape.BINARY,mediaType="application/octet-stream",published=false,queryFields={"deviceId","readOnly"})
    public void download(@PathVariable String blob,HttpServletResponse response,
            @RequestParam(required=false) String deviceId,@RequestParam(defaultValue="false") boolean readOnly)throws IOException{
        stream(service.file(blob,deviceId,readOnly),response);
    }
    @GetMapping("/editions/{edition}/files/{slot}")
    @CoreApi(value="personalLibrary.editionFile",response=byte[].class,shape=CoreApi.Shape.BINARY,mediaType="application/octet-stream",published=false,queryFields={"deviceId","readOnly"})
    public void edition(@PathVariable String edition,@PathVariable String slot,HttpServletResponse response,
            @RequestParam(required=false) String deviceId,@RequestParam(defaultValue="false") boolean readOnly)throws IOException{
        stream(service.edition(edition,slot,deviceId,readOnly),response);
    }
    private void stream(PersonalLibraryService.FileStream file,HttpServletResponse response)throws IOException{
        String mime=Set.of("application/pdf","image/png","image/jpeg","image/webp").contains(file.mime())?file.mime():"application/octet-stream";
        response.setContentType(mime);
        response.setContentLengthLong(file.length());
        response.setHeader("Cache-Control","private, no-store");
        response.setHeader("Content-Disposition","attachment");
        response.setHeader("Content-Security-Policy","sandbox; default-src 'none'");
        response.setHeader("X-Content-Type-Options","nosniff");
        response.setHeader("X-Content-SHA256",file.sha256());
        file.body().write(response.getOutputStream());
    }
}
