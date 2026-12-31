package com.ruoyi.knowledge.personallibrary;

import static com.ruoyi.knowledge.personallibrary.LibraryData.check;
import static com.ruoyi.knowledge.personallibrary.LibraryData.id;
import static com.ruoyi.knowledge.personallibrary.LibraryData.number;

import com.ruoyi.common.utils.SecurityUtils;
import com.ruoyi.knowledge.personallibrary.LibraryModels.FromProduct;
import com.ruoyi.knowledge.personallibrary.mapper.ShelfBrowseMapper;
import com.ruoyi.knowledge.personallibrary.LibraryModels.ShelfPage;
import com.ruoyi.knowledge.personallibrary.LibraryModels.ShelfNode;
import com.ruoyi.knowledge.personallibrary.LibraryModels.ShelfRow;
import com.ruoyi.knowledge.personallibrary.ShelfPaths.Chapter;
import com.ruoyi.knowledge.personallibrary.ShelfPaths.Scope;
import com.ruoyi.knowledge.productlibrary.ProductLibraryModels.ContentFile;
import com.ruoyi.knowledge.productlibrary.ProductLibraryModels.WorkSummary;
import com.ruoyi.knowledge.productlibrary.ProductLibraryQuery;
import com.ruoyi.knowledge.productlibrary.ProductLibraryQueryService;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

/** Enrich the existing visible shelf page in bulk. No per-work or per-chapter lookups. */
@Component
final class PersonalShelf {
    private final NamedParameterJdbcTemplate db;
    private final ProductLibraryQueryService products;

    private final ShelfBrowseMapper browser;

    PersonalShelf(DataSource source, ProductLibraryQueryService products, ShelfBrowseMapper browser) {
        this.browser = browser;
        this.db = new NamedParameterJdbcTemplate(source);
        this.products = products;
    }

    record Member(String work, String version, int versionNo, String resource, ContentFile file) {}
    record Version(String id, int number, ContentFile main, List<ContentFile> answers) {}
    record Selection(ShelfRow row, List<Version> versions) {}

    ShelfPage list(int page, int size) {
        var query = new ProductLibraryQuery();
        query.setPageNum(page);
        query.setPageSize(size);
        var source = products.list(query);
        var rows = resolve(source.rows()).stream().map(Selection::row).toList();
        return new ShelfPage(rows, source.total(), source.pageNum(), source.pageSize());
    }

    ShelfPage browse(int page, int size, String q, String folder, String resource) {
        var catalog = new ShelfCatalog(page, size, q, folder, resource);
        var works = catalog.fetch(browser);
        var rows = resolve(works).stream().map(Selection::row).toList();
        return catalog.page(rows);
    }

    Selection select(FromProduct request) {
        check(SecurityUtils.hasPermi("knowledge:product:list"), "当前账号无权访问书架", 403);
        check(request.folderId == null && request.typeCode == null && request.mainMemberId == null,
                "自动归档不能指定个人位置、分类或主件", 400);
        var work = products.detail(id(request.workId));
        var current = work.currentVersion();
        check(current.id().equals(id(request.workVersionId)), "书架版本已更新，请刷新重试", 409);
        var mains = current.files().stream().filter(f -> "MAIN".equals(f.role())).toList();
        check(mains.size() == 1, "无可用的书架原件", 409);
        var summary = new WorkSummary(work.id(), work.title(), work.subject(), work.resourceType(), current.id(),
                current.versionNo(), mains.get(0).productId(), List.of(), 0, 0, 0);
        var selection = resolve(List.of(summary)).get(0);
        check(selection.row().available(), selection.row().reason(), 409);
        return selection;
    }

    private List<Selection> resolve(List<WorkSummary> works) {
        if (works.isEmpty()) { return List.of(); }
        var scopes = db.query("""
                SELECT s.product_id, o.id, o.subject, o.grade, o.term, o.title,
                       (o.status='CONFIRMED' AND o.catalog_kind='TEXTBOOK') AS confirmed, s.scope_kind, n.node_id
                FROM kb_product_outline_scope s JOIN kb_outline o ON o.id=s.outline_id
                LEFT JOIN kb_product_outline_scope_node n ON n.scope_id=s.id
                WHERE s.product_id IN (:ids)
                """, Map.of("ids", works.stream().map(w -> number(w.mainProductId())).toList()),
                (r,i) -> new Scope(r.getLong(1), r.getLong(2), r.getString(3), r.getString(4),
                        r.getString(5), r.getString(6), r.getBoolean(7), r.getString(8), r.getObject(9, Long.class)));
        var books = scopes.stream().filter(s -> s.confirmed() && s.node() != null).map(Scope::book).distinct().toList();
        Map<Long,Chapter> chapters = books.isEmpty() ? Map.of() : db.query("""
                SELECT outline_id, id, parent_id, title FROM kb_outline_node WHERE outline_id IN (:books)
                """, Map.of("books", books), (r,i) -> new Chapter(r.getLong(1), r.getLong(2),
                        r.getObject(3, Long.class), r.getString(4))).stream()
                        .collect(Collectors.toMap(Chapter::id, Function.identity()));
        var locations = scopes.stream().collect(Collectors.groupingBy(Scope::product));
        var files = members(works.stream().map(WorkSummary::id).toList()).stream()
                .collect(Collectors.groupingBy(Member::work));
        return works.stream().map(w -> project(w, locations.getOrDefault(number(w.mainProductId()), List.of()),
                chapters, files.getOrDefault(w.id(), List.of()))).toList();
    }

    /** Match the render download rules for the list. Join and download revalidate with the asset services. */
    private List<Member> members(List<String> ids) {
        Long actor = SecurityUtils.getUserId();
        boolean admin = SecurityUtils.isAdmin(actor);
        var perms = SecurityUtils.getLoginUser().getPermissions();
        boolean render = admin || perms.contains("*:*:*") || perms.contains("knowledge:render:download");
        return db.query("""
                SELECT v.work_id, v.id, v.version_no, p.resource_type,
                       m.id, m.product_id, m.role, m.answer_for_id, a.asset_id, a.content_type,
                       a.file_size, a.sha256, m.page_count
                FROM kb_product_work_version v
                JOIN kb_product_work_member m ON m.version_id=v.id
                JOIN kb_product r ON r.id=m.product_id
                JOIN kb_asset a ON a.asset_id=r.asset_id AND a.status='READY'
                LEFT JOIN kb_product_profile p ON p.product_id=r.id
                WHERE v.work_id IN (:ids) AND v.state='READY'
                  AND ((m.role='MAIN' AND m.product_id=v.main_product_id)
                        OR m.role IN ('ANSWER_INLINE','ANSWER_ONLY'))
                  AND COALESCE(p.catalog_status,'DRAFT') <> 'RETIRED'
                  AND a.purpose NOT IN ('TASK_PRIVATE_INPUT','TASK_PRIVATE_RESULT')
                  AND NOT EXISTS (
                    SELECT 1 FROM kb_render_job_asset ra JOIN kb_render_job j ON j.id=ra.job_id
                    WHERE ra.asset_id=a.asset_id AND ra.asset_role IN ('OUTPUT_PDF','OUTPUT_PACKAGE')
                      AND (j.status <> 'SUCCEEDED' OR :render=0
                           OR (:admin=0 AND (j.actor_user_id IS NULL OR j.actor_user_id <> :actor)))
                  )
                ORDER BY v.work_id,v.version_no DESC,m.id
                """, Map.of("ids",ids,"admin",admin,"actor",actor,"render",render),
                (r,i) -> new Member(r.getString(1), r.getString(2), r.getInt(3), r.getString(4),
                        new ContentFile(r.getString(5), r.getString(6), r.getString(7), r.getString(8),
                                r.getString(9), null, r.getString(10), r.getLong(11), r.getString(12),
                                r.getObject(13,Integer.class), true)));
    }

    static Selection project(WorkSummary w, List<Scope> scopes, Map<Long,Chapter> chapters, List<Member> members) {
        var path = ShelfPaths.resolve(w.subject(), scopes, chapters);
        if (path.isEmpty()) {
            path = List.of(new ShelfNode("shelf:unclassified", "未分类"));
        }
        Map<String,List<Member>> groups = members.stream().collect(Collectors.groupingBy(Member::version,
                LinkedHashMap::new, Collectors.toList()));
        var versions = new ArrayList<Version>();
        boolean full = false, pure = false, available = false;
        String type = w.resourceType();
        for (var group : groups.values()) {
            var mains = group.stream().filter(m -> "MAIN".equals(m.file().role())).toList();
            if (mains.size() != 1) { continue; }
            var member = mains.get(0);
            var main = member.file();
            if (!"application/pdf".equalsIgnoreCase(main.contentType())) { continue; }
            var answers = group.stream().map(Member::file)
                    .filter(f -> main.id().equals(f.answerForId()) && Set.of("ANSWER_INLINE","ANSWER_ONLY").contains(f.role()))
                    .toList();
            versions.add(new Version(member.version(), member.versionNo(), main, answers));
            if (w.currentVersionId().equals(member.version()) && w.mainProductId().equals(main.productId())) {
                if ("HANDOUT".equals(member.resource())) { type = "HANDOUT"; }
                // Retain non-PDF attachments in the edition, but never promise a PDF preview for them.
                full = answers.stream().anyMatch(f -> "ANSWER_INLINE".equals(f.role()) && "application/pdf".equalsIgnoreCase(f.contentType()));
                pure = answers.stream().anyMatch(f -> "ANSWER_ONLY".equals(f.role()) && "application/pdf".equalsIgnoreCase(f.contentType()));
                available = true;
            }
        }
        String reason = available ? null : "当前版 PDF 不可用或无下载权限";
        var row = new ShelfRow(w.id(), w.title(), type, w.currentVersionId(), w.currentVersionNo(), path,
                full, pure, reason == null, reason, versions.stream().map(Version::id).toList(), w.updatedAt());
        return new Selection(row, versions);
    }
}
