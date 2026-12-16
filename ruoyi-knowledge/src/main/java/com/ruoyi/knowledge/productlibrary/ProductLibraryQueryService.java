package com.ruoyi.knowledge.productlibrary;

import static com.ruoyi.knowledge.productlibrary.ProductLibrarySupport.ROLES;
import static com.ruoyi.knowledge.productlibrary.ProductLibrarySupport.check;
import static com.ruoyi.knowledge.productlibrary.ProductLibrarySupport.title;
import static com.ruoyi.knowledge.service.impl.KnowledgeRules.found;
import com.ruoyi.knowledge.productlibrary.mapper.ProductLibraryMapper;
import com.ruoyi.knowledge.productlibrary.mapper.ProductLibraryPointMapper;
import com.ruoyi.knowledge.catalog.ProductResourceTypes;
import com.ruoyi.knowledge.service.IKbCatalogService;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
public class ProductLibraryQueryService {
    private final ProductLibraryMapper mapper;
    private final IKbCatalogService catalog;
    private final ProductLibraryPointMapper points;
    private com.ruoyi.knowledge.service.impl.KnowledgeDictionary dictionary;

    @org.springframework.beans.factory.annotation.Autowired
    void subjectDictionary(com.ruoyi.knowledge.service.impl.KnowledgeDictionary value) { dictionary = value; }
    public ProductLibraryQueryService(ProductLibraryMapper mapper, IKbCatalogService catalog, ProductLibraryPointMapper points) {
        this.mapper = mapper; this.catalog = catalog; this.points = points;
    }
    public ProductLibraryModels.Page list(ProductLibraryQuery query) {
        int page = query.getPageNum() == null ? 1 : query.getPageNum();
        int size = query.getPageSize() == null ? 20 : query.getPageSize();
        check(page > 0 && size > 0 && size <= 100, "页码须为正数，页长为1至100", 400);
        check(query.getTitle() == null || query.getTitle().length() <= 300, "名称条件过长", 400);
        check(query.getContainsRole() == null || query.getContainsRole().isBlank() || ROLES.contains(query.getContainsRole()), "包含内容类型无效", 400);
        if (query.getResourceType() != null && !query.getResourceType().isBlank()) { query.setResourceType(ProductResourceTypes.canonical(query.getResourceType())); }
        normalizeSubjects(query);
        query.setChapterMatch("SUBTREE");
        catalog.prepareQuery("PRODUCT", query);
        if (query.getKpId() != null) {
            var ids = points.descendants(query.getKpId()); check(!ids.isEmpty(), "考点不存在", 404); query.setKpTargetIds(ids);
        }
        long total = mapper.count(query);
        var rows = mapper.list(query, (long) (page - 1) * size, size);
        var ids = rows.stream().map(w -> w.currentVersionId).toList();
        Map<String, List<ProductLibraryRows.Member>> members = ids.isEmpty() ? Map.of() : mapper.members(ids).stream().filter(ProductLibraryQueryService::listed).collect(Collectors.groupingBy(m -> m.versionId));
        var values = rows.stream().map(w -> summary(w, members.getOrDefault(w.currentVersionId, List.of()))).toList();
        return new ProductLibraryModels.Page(values, total, page, size);
    }
    private void normalizeSubjects(ProductLibraryQuery query) {
        var supplied = query.getSubjects();
        if (supplied == null || supplied.isEmpty()) { return; }
        check(supplied.size() <= 20 && supplied.stream().allMatch(s -> s != null && !s.isBlank() && s.length() <= 40),
                "学科筛选无效", 400);
        var selected = supplied.stream().distinct().toList();
        for (String subject : selected) { dictionary.validate("kb_subject", subject, "学科"); }
        check(query.getSubject() == null || query.getSubject().isBlank()
                || selected.size() == 1 && selected.contains(query.getSubject()), "单科和多科学科筛选冲突", 400);
        if (selected.size() == 1) {
            query.setSubject(selected.get(0));
            query.setSubjects(null);
            return;
        }
        check(blank(query.getTextbookVersion()) && blank(query.getGrade()) && blank(query.getTerm())
                && query.getOutlineId() == null && query.getOutlineNodeId() == null,
                "多学科不能同时使用单学科教材范围", 400);
        query.setSubjects(selected);
    }
    private boolean blank(String value) { return value == null || value.isBlank(); }

    public ProductLibraryModels.VersionPage versions(String id, int page, int size) {
        check(page > 0 && size > 0 && size <= 100, "页码须为正数，页长为1至100", 400);
        active(id);
        long total = mapper.countVersions(id);
        var rows = mapper.versions(id, (long) (page - 1) * size, size).stream().map(v ->
                new ProductLibraryModels.VersionSummary(v.id, v.workId, v.versionNo, v.state, v.createdAt, v.note)).toList();
        return new ProductLibraryModels.VersionPage(rows, total, page, size);
    }

    public ProductLibraryModels.WorkDetail detail(String id) {
        var work = active(id);
        var version = found(mapper.version(work.currentVersionId));
        var related = mapper.related(id).stream().map(r -> new ProductLibraryModels.RelationView(r.relationId, r.workId, title(r.title), r.type, r.baseVersionId, r.currentVersionNo, r.direction)).toList();
        return new ProductLibraryModels.WorkDetail(work.id, title(work.title), work.subject, ProductResourceTypes.canonical(work.resourceType),
                String.valueOf(work.rowVersion), view(version, false), related);
    }
    /** Writer response uses current reads even when the enclosing legacy transaction is REPEATABLE_READ. */
    @Transactional
    public ProductLibraryModels.WorkDetail registeredDetail(String id) {
        var work = found(mapper.currentWork(id));
        check("ACTIVE".equals(work.state) && !"RETIRED".equals(work.catalogStatus), "主成品尚未就绪或已停用", 409);
        var version = found(mapper.currentVersion(work.currentVersionId));
        var files = mapper.currentMembers(List.of(version.id)).stream().map(ProductLibraryQueryService::fileView).toList();
        var view = new ProductLibraryModels.VersionView(version.id, version.workId, version.versionNo, version.state, files, version.createdAt, version.note);
        var related = mapper.related(id).stream().map(r -> new ProductLibraryModels.RelationView(r.relationId, r.workId, title(r.title), r.type, r.baseVersionId, r.currentVersionNo, r.direction)).toList();
        return new ProductLibraryModels.WorkDetail(work.id, title(work.title), work.subject, ProductResourceTypes.canonical(work.resourceType), String.valueOf(work.rowVersion), view, related);
    }
    public ProductLibraryModels.VersionView version(String workId, String versionId) {
        active(workId); var version = found(mapper.version(versionId));
        check(workId.equals(version.workId), "版本不属于该主成品", 404);
        check("READY".equals(version.state), "该版本已停用", 409);
        return view(version, true);
    }
    public ProductLibraryModels.ContentFile file(String workId, String memberId) {
        active(workId); var member = found(mapper.member(workId, memberId));
        var version = found(mapper.version(member.versionId));
        check("READY".equals(version.state), "该版本已停用", 409);
        check("READY".equals(member.assetStatus), "文件暂不可取回", 409);
        return fileView(member);
    }
    private ProductLibraryRows.Work active(String id) {
        var work = found(mapper.work(id));
        check("ACTIVE".equals(work.state) && work.currentContentAvailable && !"RETIRED".equals(work.catalogStatus), "主成品尚未就绪或已停用", 409);
        return work;
    }
    private static boolean listed(ProductLibraryRows.Member member) {
        return !"RETIRED".equals(member.catalogStatus);
    }

    private ProductLibraryModels.VersionView view(ProductLibraryRows.Version v, boolean historical) {
        var files = mapper.members(List.of(v.id)).stream().filter(m -> historical || listed(m))
                .map(ProductLibraryQueryService::fileView).toList();
        return new ProductLibraryModels.VersionView(v.id, v.workId, v.versionNo, v.state, files, v.createdAt, v.note);
    }
    private static ProductLibraryModels.WorkSummary summary(ProductLibraryRows.Work w, List<ProductLibraryRows.Member> members) {
        return new ProductLibraryModels.WorkSummary(w.id, title(w.title), w.subject, ProductResourceTypes.canonical(w.resourceType), w.currentVersionId,
                w.currentVersionNo, String.valueOf(w.mainProductId), members.stream().map(m -> m.role).distinct().toList(), members.size(), w.relatedCount, w.updatedAt);
    }
    static ProductLibraryModels.ContentFile fileView(ProductLibraryRows.Member m) {
        return new ProductLibraryModels.ContentFile(m.id, String.valueOf(m.productId), m.role, m.answerForId,
                String.valueOf(m.assetId), m.fileName, m.contentType, m.size, m.sha256, m.pageCount, "READY".equals(m.assetStatus));
    }
}
