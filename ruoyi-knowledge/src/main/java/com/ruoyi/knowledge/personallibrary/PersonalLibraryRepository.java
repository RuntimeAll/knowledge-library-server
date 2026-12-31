package com.ruoyi.knowledge.personallibrary;

import static com.ruoyi.knowledge.personallibrary.LibraryData.JSON;
import static com.ruoyi.knowledge.personallibrary.LibraryData.check;
import static com.ruoyi.knowledge.personallibrary.LibraryData.id;
import static com.ruoyi.knowledge.personallibrary.LibraryData.number;
import static com.ruoyi.knowledge.personallibrary.LibraryData.payload;
import static com.ruoyi.knowledge.personallibrary.LibraryData.read;
import static com.ruoyi.knowledge.personallibrary.LibraryData.uuid;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Commit;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Outline;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Outlines;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Receipt;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Revision;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Row;
import com.ruoyi.knowledge.personallibrary.InboxModels.Entry;
import com.ruoyi.knowledge.personallibrary.InboxModels.Page;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class PersonalLibraryRepository {
    private final JdbcTemplate db;
    PersonalLibraryRepository(DataSource source) { db=new JdbcTemplate(source); }

    void createSpace(long user) {
        db.update("INSERT INTO kb_personal_space(space_id,owner_user_id) VALUES(?,?) ON DUPLICATE KEY UPDATE owner_user_id=owner_user_id",uuid(),user);
    }
    LibraryTransaction open(long user,String expected,boolean lock) {
        var rows=db.query("SELECT space_id,last_seq,quota_bytes FROM kb_personal_space WHERE owner_user_id=?"+(lock?" FOR UPDATE":""),
                (rs,n)->new LibraryTransaction(this,rs.getString(1),rs.getLong(2),rs.getObject(3,Long.class)),user);
        check(!rows.isEmpty(),"请先初始化个人空间",404);
        var t=rows.get(0);
        check(expected==null||t.space.equals(expected),"当前账号与空间不匹配",403);
        return t;
    }
    void publish(LibraryTransaction t) {
        db.update("UPDATE kb_personal_space SET last_seq=? WHERE space_id=?",t.seq,t.space);
    }
    Receipt replay(String space,String op,String hash) {
        var old=db.query("SELECT fingerprint,receipt FROM kb_personal_operation WHERE space_id=? AND op_id=?",
                (rs,i)->{check(hash.equals(rs.getString(1)),"操作号已用于其他内容",409);return JSON.readValue(rs.getString(2),Receipt.class);},space,op);
        return old.isEmpty()?null:old.get(0);
    }
    boolean retiredUpload(String space,String upload) {
        return db.queryForObject("SELECT COUNT(*) FROM kb_personal_record WHERE space_id=? AND kind='gcDone' AND record_id=?",
                Integer.class,space,upload)==1;
    }
    void replaceRetiredUpload(Receipt receipt, String hash) {
        check(db.update("UPDATE kb_personal_operation SET receipt=? WHERE space_id=? AND op_id=? AND fingerprint=?",
                JSON.writeValueAsString(receipt),receipt.spaceId,receipt.opId,hash)==1,"旧回执已变更",409);
    }
    void remember(Receipt r,String hash) {
        db.update("INSERT INTO kb_personal_operation(space_id,op_id,fingerprint,receipt) VALUES(?,?,?,?)",
                r.spaceId,r.opId,hash,JSON.writeValueAsString(r));
    }
    <T extends Row> List<T> rows(String space,String kind,Class<T> type) {
        return db.query("SELECT payload FROM kb_personal_record WHERE space_id=? AND kind=? ORDER BY changed_seq",
                (r,n)->read(r.getString(1),type),space,kind);
    }
    <T extends Row> T row(String space,String kind,String key,Class<T> type,boolean active) {
        var rows=db.query("SELECT payload FROM kb_personal_record WHERE space_id=? AND kind=? AND record_id=?",
                (r,n)->read(r.getString(1),type),space,kind,id(key));
        check(!rows.isEmpty(),"找不到该资料或目录",404);
        var r=rows.get(0);
        check(!active||r.trashedAt==null,"请先恢复已回收的内容",409);
        return r;
    }
    Entry delivery(String space, String deliveryId) {
        var rows = db.query("SELECT payload FROM kb_personal_record WHERE space_id=? AND kind='inbox' AND record_id=?",
                (r,n) -> read(r.getString(1), Entry.class), space, id(deliveryId));
        return rows.isEmpty() ? null : rows.get(0);
    }

    Page inbox(String space, int page, int size, String status, String resultId) {
        check(page > 0 && page <= 100000 && size > 0 && size <= 100, "分页无效", 400);
        var args = new ArrayList<Object>();
        args.add(space);
        var where = " FROM kb_personal_record WHERE space_id=? AND kind='inbox'";
        if (status != null) {
            where += " AND JSON_UNQUOTE(JSON_EXTRACT(payload,'$.status'))=?";
            args.add(LibraryData.oneOf(status,"PENDING","IGNORED","SAVED"));
        }
        if (resultId != null) {
            where += " AND record_id=?";
            args.add(PersonalInbox.key(resultId));
        }
        long total = db.queryForObject("SELECT COUNT(*)" + where, Long.class, args.toArray());
        args.add(size);
        args.add((page-1)*size);
        var rows = db.query("SELECT payload" + where + " ORDER BY changed_seq DESC,record_id DESC LIMIT ? OFFSET ?",
                (r,n) -> read(r.getString(1), Entry.class), args.toArray());
        return new Page(space, rows, total, page, size);
    }

    // An edition can be announced before its predecessor has been accepted. Repairs do not own it.
    Entry announced(String space, String edition) {
        var rows = db.query("""
                SELECT payload FROM kb_personal_record WHERE space_id=? AND kind='inbox'
                    AND JSON_UNQUOTE(JSON_EXTRACT(payload,'$.editionId'))=?
                    AND JSON_UNQUOTE(JSON_EXTRACT(payload,'$.mode')) IN ('CREATE','APPEND')
                LIMIT 1
                """, (r,n) -> read(r.getString(1), Entry.class), space, id(edition));
        return rows.isEmpty() ? null : rows.get(0);
    }

    void checkWork(String space, String workKey, String itemId, boolean create) {
        var rows = db.query("""
                SELECT JSON_UNQUOTE(JSON_EXTRACT(payload,'$.workKey')),JSON_UNQUOTE(JSON_EXTRACT(payload,'$.itemId'))
                FROM kb_personal_record WHERE space_id=? AND kind='inbox'
                    AND (JSON_UNQUOTE(JSON_EXTRACT(payload,'$.workKey'))=?
                        OR JSON_UNQUOTE(JSON_EXTRACT(payload,'$.itemId'))=?)
                LIMIT 1
                """, (r,n) -> workKey.equals(r.getString(1)) && itemId.equals(r.getString(2)), space, workKey, itemId);
        check(rows.isEmpty() || (!create && rows.get(0)), "作品和个人资料标识不匹配，请核对原交付", 409);
    }

    void unused(String space, String kind, String key) {
        check(db.queryForObject("SELECT COUNT(*) FROM kb_personal_record WHERE space_id=? AND kind IN (?,?) AND record_id=?",
                Long.class,space,kind,"_"+kind,key)==0,"标识已被使用",409);
    }

    void save(String space,Row row,long version,long seq) {
        if(version==0) {
            unused(space,row.kind(),row.key());
            db.update("INSERT INTO kb_personal_record(space_id,kind,record_id,row_version,changed_seq,payload) VALUES(?,?,?,?,?,?)",
                    space,row.kind(),row.key(),1,seq,payload(row));
        } else {
            int n=db.update("UPDATE kb_personal_record SET row_version=?,changed_seq=?,payload=? WHERE space_id=? AND kind=? AND record_id=? AND row_version=?",
                    version+1,seq,payload(row),space,row.kind(),row.key(),version);
            check(n==1,"记录已在其他设备更新",409);
        }
    }
    // Detach under the same owner lock. No object-store calls in the transaction.
    void detach(String space, String kind, String key) {
        // A manual clear credits only the last owner of a completed private upload.
        // Unattached uploads and automatic R4 expiry keep their original accounting.
        db.update("""
            INSERT INTO kb_personal_record(space_id,kind,record_id,row_version,changed_seq,payload)
            SELECT r.space_id,'unbilled',r.upload_id,1,0,JSON_OBJECT()
            FROM kb_personal_ref r JOIN kb_personal_upload u ON u.space_id=r.space_id AND u.upload_id=r.upload_id
            WHERE r.space_id=? AND r.kind=? AND r.record_id=? AND u.completed_at IS NOT NULL
              AND NOT EXISTS (SELECT 1 FROM kb_personal_ref sibling
                WHERE sibling.space_id=r.space_id AND sibling.upload_id=r.upload_id
                  AND (sibling.kind<>r.kind OR sibling.record_id<>r.record_id))
            """,space,kind,key);
        PersonalExpiryRepository.detachOwner(db,space,kind,key,false);
    }
    void retire(String space, Row row, long seq) {
        detach(space,row.kind(),row.key());
        if (row instanceof LibraryModels.Draft) {
            db.update("DELETE FROM kb_personal_revision WHERE space_id=? AND draft_id=?",space,row.key());
        }
        // Keep the reserved identifier, not the personal content. Never reuse an offline client's ID.
        check(db.update("""
            UPDATE kb_personal_record SET kind=?,row_version=row_version+1,changed_seq=?,payload=JSON_OBJECT()
            WHERE space_id=? AND kind=? AND record_id=? AND row_version=?
            ""","_"+row.kind(),seq,space,row.kind(),row.key(),number(row.rowVersion))==1,"内容状态已变化",409);
    }
    Revision revision(String space,String draft,String rev) {
        var rows=db.query("SELECT revision,manifest,preview_blob_id FROM kb_personal_revision WHERE space_id=? AND draft_id=? AND revision=?",
            (rs,i)->new Revision(draft,rs.getString(1),JSON.readTree(rs.getString(2)),rs.getString(3)),space,draft,number(rev));
        check(!rows.isEmpty(),"没有该版本手稿",404);
        return rows.get(0);
    }
    void preview(String space,String draft,String rev,String blob) {
        check(db.update("UPDATE kb_personal_revision SET preview_blob_id=? WHERE space_id=? AND draft_id=? AND revision=? AND preview_blob_id IS NULL",
                blob,space,draft,number(rev))==1,"此修订已有预览",409);
    }
    void commit(String space,String draft,long next,Commit r) {
        db.update("INSERT INTO kb_personal_revision(space_id,draft_id,revision,op_id,manifest,preview_blob_id) VALUES(?,?,?,?,?,?)",
                space,draft,next,r.opId,r.manifest.toString(),r.previewBlobId);
    }
    Outlines outlines(int page,int size,String title) {
        check(page>0 && page<=100000 && size>=1 && size<=100,"分页无效",400);
        String term=title==null?"":title.strip();
        String where=" FROM kb_outline WHERE status='CONFIRMED' AND catalog_kind='TEXTBOOK' AND LOCATE(?,title)>0";
        long total=db.queryForObject("SELECT COUNT(*)"+where,Long.class,term);
        return new Outlines(total,db.query("SELECT id,title,subject,grade,term,textbook_version"+where+" ORDER BY id LIMIT ? OFFSET ?",
            (r,n)->new Outline(r.getString(1),r.getString(2),r.getString(3),r.getString(4),r.getString(5),r.getString(6)),term,size,(page-1)*size));
    }
}
