package com.ruoyi.knowledge.courseware;

import static com.ruoyi.knowledge.courseware.Courseware.*;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.SecurityUtils;
import com.ruoyi.knowledge.catalog.KbCatalogProfile;
import com.ruoyi.knowledge.courseware.CoursewareRepository.Entry;
import com.ruoyi.knowledge.courseware.CoursewareStorage.File;
import com.ruoyi.knowledge.domain.KbProduct;
import com.ruoyi.knowledge.service.IKbProductService;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

@Service
public class CoursewareService {
    private final CoursewareRepository repo;
    private final CoursewareStorage storage;
    private final IKbProductService products;
    private final TransactionTemplate tx;
    public CoursewareService(CoursewareRepository repo, CoursewareStorage storage,
                             IKbProductService products, PlatformTransactionManager manager) {
        this.repo=repo; this.storage=storage; this.products=products; this.tx=new TransactionTemplate(manager);
    }
    static Query validate(Query q,boolean management) {
        check(q.pageNum()>0 && q.pageSize()>0 && q.pageSize()<=100,"分页范围无效",400);
        String sort=optional(q.sort())==null?"newest":q.sort();
        check(List.of("newest","oldest","name","nameDesc").contains(sort),"排序无效",400);
        String format=optional(q.format());
        check(format==null || format.equals("HTML") || format.equals("PDF"),"类型无效",400);
        String keyword=optional(q.q());
        check(keyword==null || keyword.length()<=150,"搜索词过长",400);
        String folder=optional(q.folderId());
        return new Query(folder==null?null:id(folder),keyword,sort,q.pageNum(),q.pageSize(),format,
            management?q.isPublic():Boolean.TRUE);
    }
    @Transactional(readOnly=true)
    public Page list(Query request,boolean management) {
        if (management) { admin(); }
        var q=validate(request,management);
        var tree=new CoursewareFolders(repo.folders(false));
        if (!management) { tree.restrictTo(repo.visibleFolders()); }
        var p=repo.list(q,tree.subtree(q.folderId()));
        return new Page(p.rows().stream().map(e->row(e,tree)).toList(),p.total(),tree.all());
    }
    static Row row(Entry e,CoursewareFolders tree) {
        check(e!=null,"课件不存在或已下架",404);
        String ext=e.format().equals("PDF")?".pdf":".html";
        String name=e.title().toLowerCase(java.util.Locale.ROOT).endsWith(ext)?e.title():e.title()+ext;
        return new Row(e.workId(),e.title(),e.folderId(),tree.path(e.folderId())+name,e.format(),
            e.sha256(),e.size(),e.updatedAt(),e.keywords(),e.legacyPath(),e.isPublic(),e.onlineUrl(),e.offline(),e.coverAssetId());
    }
    @Transactional(readOnly=true)
    public Row detail(String id) {
        return row(repo.find(id(id),true),new CoursewareFolders(repo.folders(false)));
    }
    public String legacyId(String path) {
        try {
            check(path!=null && path.equals(legacy(path)),"课件不可用",404);
            String key=repo.legacy(path);
            check(key!=null,"课件不可用",404);
            return id(key);
        } catch (ServiceException e) { throw new ServiceException("课件不可用",404); }
    }
    public CoursewareStorage.Content content(String id,boolean cover) {
        Entry e=repo.find(id(id),true);
        check(e!=null,"课件不存在或已下架",404);
        return storage.open(e,cover);
    }
    @Transactional
    public Folder folder(FolderCommand cmd) {
        admin();
        try { return new CoursewareFolders(repo.folders(true)).change(cmd,repo); }
        catch (DuplicateKeyException ex) { throw new ServiceException("同级目录已存在，请刷新",409); }
    }
    static String keywords(String value) {
        String s=value==null?"":value.strip();
        check(s.length()<=1000 && s.indexOf(0)<0,"关键词过长或无效",400);
        return s;
    }
    static String legacy(String input) {
        String path=optional(input);
        if (path==null) { return null; }
        check(path.length()<=700 && !path.startsWith("/") && !path.contains("\\") && !path.contains("?") &&
            !path.contains("#") && path.matches("(?i).+\\.(?:html?|pdf)"),"原路径无效",400);
        for (var part:path.split("/")) { label(part,255); }
        return path;
    }
    @Transactional
    public Row update(Update cmd) {
        admin();
        var tree=new CoursewareFolders(repo.folders(true));
        var e=repo.lock(id(cmd.workId()),null,null,null);
        check(e!=null,"课件不存在",404);
        var next=new Entry(e.workId(),cmd.title()==null?e.title():label(cmd.title(),300),
            cmd.folderId()==null?e.folderId():tree.checkParent(cmd.folderId()),e.format(),e.sha256(),e.size(),e.updatedAt(),
            cmd.keywords()==null?e.keywords():keywords(cmd.keywords()),e.legacyPath(),
            cmd.isPublic()==null?e.isPublic():cmd.isPublic(),e.onlineUrl(),e.offline(),e.coverAssetId(),e.assetId());
        return save(e,next,tree);
    }

    // Upload verified objects before taking database locks. Retrying reuses the original object keys.
    public Row upload(Upload cmd,MultipartFile file,MultipartFile cover) {
        admin();
        var main=CoursewareStorage.inspect(file,false);
        var img=cover==null?null:CoursewareStorage.inspect(cover,true);
        check(optional(cmd.onlineUrl())==null || CoursewareStorage.ADVENTURE.equals(cmd.onlineUrl()),"在线入口不在允许范围",400);
        String work=optional(cmd.workId())==null?null:id(cmd.workId());
        String path=legacy(cmd.legacyPath());
        String title=label(cmd.title(),300);
        if (cmd.keywords()!=null) { keywords(cmd.keywords()); }
        String folder=new CoursewareFolders(repo.folders(false)).checkParent(cmd.folderId());
        var old=repo.lock(work,path,folder,title);
        validateUpload(cmd,main,old,work,path);
        long asset=storage.store(main).getAssetId();
        Long picture=img==null?null:storage.store(img).getAssetId();
        try {
            return tx.execute(status->{
                var tree=new CoursewareFolders(repo.folders(true));
                tree.checkParent(folder);
                var e=repo.lock(work,path,folder,title);
                String original=validateUpload(cmd,main,e,work,path);
                storage.confirm(asset,main);
                if (picture!=null) { storage.confirm(picture,img); }
                String stable=e!=null?e.workId():(work==null?newWork(title,asset):work);
                String display=e!=null?e.title():(original!=null?original:title);
                String link=cmd.onlineUrl()==null && e!=null ? e.onlineUrl() : optional(cmd.onlineUrl());
                var next=new Entry(stable,display,cmd.folderId()==null && e!=null?e.folderId():folder,main.format(),
                    main.digest(),main.bytes().length,e==null?0:e.updatedAt(),
                    cmd.keywords()==null && e!=null?e.keywords():keywords(cmd.keywords()),
                    path==null && e!=null?e.legacyPath():path,e==null || e.isPublic(),link,link==null && main.offline(),
                    picture==null?(e==null?null:e.coverAssetId()):picture.toString(),
                    e!=null && e.sha256().equals(main.digest())?e.assetId():asset);
                return save(e,next,tree);
            });
        } catch (DuplicateKeyException ex) { throw new ServiceException("原路径或课件已登记，请刷新并核对",409); }
    }
    private String validateUpload(Upload cmd,File main,Entry e,String work,String path) {
        if (e==null) {
            if (work==null) {
                check(optional(cmd.expectedSha256())==null,"待覆盖课件不存在，请核对编号",409);
                return null;
            }
            var root=repo.root(work,main.digest());
            check(root!=null,"挂接成品组须与组内冻结的主文件相符",409);
            return root.title();
        }
        check(e.legacyPath()==null || path==null || path.equals(e.legacyPath()),"原路径与课件不匹配",409);
        check(e.format().equals(main.format()),"覆盖前后文件类型必须相同",409);
        check(e.sha256().equals(main.digest()) || e.sha256().equalsIgnoreCase(cmd.expectedSha256()),
            "课件已变化，请刷新并用原文件摘要确认覆盖",409);
        return e.title();
    }
    private String newWork(String title,long asset) {
        var product=new KbProduct();
        var profile=new KbCatalogProfile();
        profile.setResourceType("COURSEWARE");
        product.setProfile(profile); product.setTitle(title); product.setAssetId(asset);
        String user=SecurityUtils.getUsername();
        product.setCreateBy(user);
        long root=products.createForComposition(product).getId();
        String id=UUID.randomUUID().toString();
        repo.addWork(id,root,title,user,System.currentTimeMillis());
        return id;
    }
    private Row save(Entry old,Entry next,CoursewareFolders tree) {
        if (next.equals(old)) { return row(next,tree); }
        long now=Math.max(System.currentTimeMillis(),next.updatedAt()+1);
        repo.save(new Entry(next.workId(),next.title(),next.folderId(),next.format(),next.sha256(),next.size(),now,
            next.keywords(),next.legacyPath(),next.isPublic(),next.onlineUrl(),next.offline(),next.coverAssetId(),next.assetId()),old==null);
        return row(repo.find(next.workId(),false),tree);
    }
}
