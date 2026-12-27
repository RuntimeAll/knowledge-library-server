package com.ruoyi.knowledge.courseware;

import static com.ruoyi.knowledge.courseware.Courseware.*;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** The two courseware tables contain only current state. Never join by title or digest across works. */
@Repository
public class CoursewareRepository {
    private final JdbcTemplate db;
    public CoursewareRepository(DataSource ds) { db = new JdbcTemplate(ds); }

    record Entry(String workId,String title,String folderId,String format,String sha256,long size,long updatedAt,
                 String keywords,String legacyPath,boolean isPublic,String onlineUrl,boolean offline,String coverAssetId,
                 long assetId) {}
    record Slice(List<Entry> rows,long total) {}
    record Root(String title) {}
    private static final String FROM = """
          FROM kb_courseware c
          JOIN kb_product_work w ON w.id=c.work_id
          JOIN kb_asset a ON a.asset_id=c.asset_id AND a.status='READY'
          WHERE 1=1
        """;
    private static final String SELECT = """
        SELECT c.work_id,w.title,c.folder_id,a.content_type,a.sha256,a.file_size,c.updated_at,c.keywords,
               c.legacy_path,c.is_public,c.online_url,a.external_key,c.cover_asset_id,c.asset_id
        """ + FROM;
    private List<Entry> query(String suffix, Object... args) {
        return db.query(SELECT + suffix,(r,n)-> new Entry(r.getString(1), r.getString(2), r.getString(3),
            "application/pdf".equals(r.getString(4)) ? "PDF" : "HTML", r.getString(5),r.getLong(6),r.getLong(7),
            r.getString(8),r.getString(9),r.getBoolean(10),r.getString(11),r.getString(11)==null
                && ("application/pdf".equals(r.getString(4)) || String.valueOf(r.getString(12)).startsWith("cw:local:")),
            r.getString(13),r.getLong(14)), args);
    }
    Slice list(Query q, Collection<String> folders) {
        StringBuilder where = new StringBuilder();
        var args = new ArrayList<Object>();
        if (folders != null) {
            if (folders.isEmpty()) { return new Slice(List.of(),0); }
            where.append(" AND c.folder_id IN (").append(String.join(",",Collections.nCopies(folders.size(),"?"))).append(")");
            args.addAll(folders);
        }
        if (q.isPublic()!=null) { where.append(" AND c.is_public=?"); args.add(q.isPublic()); }
        if (q.format()!=null) {
            where.append(" AND a.content_type=?");
            args.add("PDF".equals(q.format()) ? "application/pdf" : "text/html");
        }
        if (q.q()!=null) {
            where.append(" AND (LOCATE(?,w.title)>0 OR LOCATE(?,c.keywords)>0)");
            args.add(q.q()); args.add(q.q());
        }
        long total = db.queryForObject("SELECT COUNT(*) " + FROM + where,Long.class,args.toArray());
        String order = switch (q.sort()) {
            case "oldest" -> "c.updated_at ASC";
            case "name" -> "CONVERT(w.title USING gbk) ASC";
            case "nameDesc" -> "CONVERT(w.title USING gbk) DESC";
            default -> "c.updated_at DESC";
        };
        args.add(q.pageSize()); args.add((q.pageNum()-1L)*q.pageSize());
        return new Slice(query(where+" ORDER BY "+order+",c.work_id LIMIT ? OFFSET ?",args.toArray()),total);
    }
    String legacy(String path) {
        return db.queryForList("SELECT c.work_id " + FROM + " AND c.is_public=1 AND c.legacy_path=?",String.class,path)
            .stream().findFirst().orElse(null);
    }
    Entry find(String key, boolean visible) {
        return query(" AND c.work_id=?"+(visible ? " AND c.is_public=1" : ""),key).stream().findFirst().orElse(null);
    }
    Entry lock(String work,String legacy,String folder,String title) {
        if (work!=null) { return query(" AND c.work_id=? FOR UPDATE", work).stream().findFirst().orElse(null); }
        if (legacy!=null) { return query(" AND c.legacy_path=? FOR UPDATE", legacy).stream().findFirst().orElse(null); }
        var candidates = query(" AND c.folder_id <=> ? AND w.title=? LIMIT 2 FOR UPDATE",folder,title);
        check(candidates.size()<2,"存在多份同名课件，请指定课件编号",409);
        return candidates.stream().findFirst().orElse(null);
    }
    Root root(String work,String digest) {
        return db.query("""
            SELECT w.title FROM kb_product_work w
            JOIN kb_product_work_version v ON v.id=w.current_version_id AND v.work_id=w.id AND v.state='READY'
            JOIN kb_product active ON active.id=v.main_product_id AND COALESCE(active.root_product_id,active.id)=w.main_root_id
            JOIN kb_product p ON (p.root_product_id=w.main_root_id OR (p.root_product_id IS NULL AND p.id=w.main_root_id))
            JOIN kb_asset a ON a.asset_id=p.asset_id AND a.status='READY'
            LEFT JOIN kb_product_profile profile ON profile.product_id=p.id
            WHERE w.id=? AND w.state='ACTIVE' AND a.sha256=?
              AND COALESCE(profile.catalog_status,'DRAFT')<>'RETIRED'
              AND COALESCE(profile.audience_role,'') NOT IN ('INLINE_ANSWER','ANSWER_ONLY')
              AND NOT EXISTS (SELECT 1 FROM kb_product_work_member m WHERE m.product_id=p.id AND m.role<>'MAIN')
              AND (p.id=v.main_product_id OR p.version_no<active.version_no)
            ORDER BY p.version_no DESC LIMIT 1 FOR UPDATE
            """,(rs,n)->new Root(rs.getString(1)),work,digest).stream().findFirst().orElse(null);
    }
    void addWork(String id,long root,String title,String user,long now) {
        db.update("""
            INSERT INTO kb_product_work(id,origin_key,main_root_id,title,resource_type,state,create_by,created_at,updated_at)
            VALUES(?,?,?,?,'COURSEWARE','COURSEWARE',?,?,?)
            """,id,"courseware:"+id,root,title,user,now,now);
    }
    void save(Entry e,boolean insert) {
        if (insert) {
            db.update("""
                INSERT INTO kb_courseware(work_id,folder_id,asset_id,online_url,cover_asset_id,keywords,legacy_path,is_public,updated_at)
                VALUES(?,?,?,?,?,?,?,?,?)
                """,e.workId(),e.folderId(),e.assetId(),e.onlineUrl(),e.coverAssetId(),e.keywords(),e.legacyPath(),e.isPublic(),e.updatedAt());
        } else {
            db.update("""
                UPDATE kb_courseware SET folder_id=?,asset_id=?,online_url=?,cover_asset_id=?,keywords=?,legacy_path=?,
                    is_public=?,updated_at=? WHERE work_id=?
                """,e.folderId(),e.assetId(),e.onlineUrl(),e.coverAssetId(),e.keywords(),e.legacyPath(),e.isPublic(),e.updatedAt(),e.workId());
        }
        db.update("UPDATE kb_product_work SET title=?,updated_at=?,row_version=row_version+1 WHERE id=?",
            e.title(),e.updatedAt(),e.workId());
    }

    List<Folder> folders(boolean lock) {
        return db.query("SELECT id,parent_id,name,sort_order,outline_node_id FROM kb_courseware_folder ORDER BY sort_order,name,id"+
            (lock?" FOR UPDATE":""),(r,n)->new Folder(r.getString(1),r.getString(2),r.getString(3),r.getInt(4),r.getString(5)));
    }
    List<String> visibleFolders() {
        return db.queryForList("SELECT DISTINCT folder_id FROM kb_courseware WHERE is_public=1 AND folder_id IS NOT NULL",String.class);
    }
    void folder(Folder f,boolean create) {
        if (f.outlineNodeId()!=null) {
            check(db.queryForObject("SELECT COUNT(*) FROM kb_outline_node WHERE id=?",Integer.class, f.outlineNodeId())==1,
                "大纲节点不存在",400);
        }
        if (create) {
            db.update("INSERT INTO kb_courseware_folder(id,parent_id,name,sort_order,outline_node_id,created_at) VALUES(?,?,?,?,?,?)",
                f.id(),f.parentId(),f.name(),f.sortOrder(),f.outlineNodeId(),System.currentTimeMillis());
        } else {
            db.update("UPDATE kb_courseware_folder SET parent_id=?,name=?,sort_order=?,outline_node_id=? WHERE id=?",
                f.parentId(),f.name(),f.sortOrder(),f.outlineNodeId(),f.id());
        }
    }
}
