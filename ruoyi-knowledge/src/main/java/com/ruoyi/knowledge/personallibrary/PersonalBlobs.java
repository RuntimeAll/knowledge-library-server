package com.ruoyi.knowledge.personallibrary;

import static com.ruoyi.knowledge.personallibrary.LibraryData.check;
import static com.ruoyi.knowledge.personallibrary.LibraryData.digest;
import static com.ruoyi.knowledge.personallibrary.LibraryData.number;
import static com.ruoyi.knowledge.personallibrary.LibraryData.oneOf;
import static com.ruoyi.knowledge.personallibrary.LibraryData.sha;
import static com.ruoyi.knowledge.personallibrary.LibraryData.text;
import static com.ruoyi.knowledge.personallibrary.LibraryData.uuid;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.storage.KbStorageProperties;
import com.ruoyi.knowledge.storage.ObjectStorage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/** Only private references are served. The generic kb_asset endpoints never see these object keys. */
@Component
final class PersonalBlobs {
    static final int PART = 1024 * 1024;
    private final JdbcTemplate db;
    private final ObjectStorage objects;
    private final KbStorageProperties storage;
    record Upload(String id,String purpose,String hash,long size,String mime,String bucket,boolean ready) {}
    record Piece(int n,String hash,String key,String version) {}
    PersonalBlobs(DataSource source,ObjectStorage objects,KbStorageProperties storage) {
        this.db=new JdbcTemplate(source); this.objects=objects; this.storage=storage;
    }
    Upload get(String space,String blob) {
        var rows=db.query("""
            SELECT * FROM kb_personal_upload u WHERE space_id=? AND upload_id=? AND NOT EXISTS (
                SELECT 1 FROM kb_personal_record r WHERE r.space_id=u.space_id AND r.kind='gc'
                    AND r.record_id=u.upload_id)
            """,
            (r,i)->new Upload(blob,r.getString("purpose"),r.getString("sha256"),r.getLong("bytes_total"),
                    r.getString("mime_type"),r.getString("bucket_name"),r.getTimestamp("completed_at")!=null),space,blob);
        check(!rows.isEmpty(),"文件不存在",404);
        return rows.get(0);
    }
    List<Piece> parts(String space,String upload) {
        return db.query("SELECT * FROM kb_personal_part WHERE space_id=? AND upload_id=? ORDER BY part_no",
                (r,i)->new Piece(r.getInt("part_no"),r.getString("sha256"),r.getString("object_key"),r.getString("version_id")),space,upload);
    }
    LibraryModels.Receipt begin(String space,LibraryModels.Upload request) {
        String purpose=oneOf(request.purpose,"PDF","BODY","ASSET","PREVIEW");
        String hash=text(request.sha256,"sha256",64).toLowerCase(Locale.ROOT);
        String mime=text(request.mimeType,"mimeType",150).toLowerCase(Locale.ROOT);
        check(hash.matches("[0-9a-f]{64}") && mime.matches("[a-z0-9.+-]+/[a-z0-9._+-]+"),"摘要或文件格式错误",400);
        long size=number(request.size);
        check(size>0 && size<=storage.getMaxFileSize(),"文件大小超出限制",413);
        var rows=db.queryForList("SELECT upload_id FROM kb_personal_upload WHERE space_id=? AND purpose=? AND sha256=?",String.class,space,purpose,hash);
        String upload=rows.isEmpty()?uuid():rows.get(0);
        if (rows.isEmpty()) { db.update("INSERT INTO kb_personal_upload (space_id,upload_id,purpose,sha256,bytes_total,mime_type,bucket_name) VALUES (?,?,?,?,?,?,?)",
                space,upload,purpose,hash,size,mime,storage.getBucket()); }
        var file=get(space,upload);
        check(file.size()==size && file.mime().equals(mime),"重复上传的元数据不一致",409);
        var result=new LibraryModels.Receipt();result.uploadId=upload;return result;
    }
    void status(String space,LibraryModels.Receipt result) {
        String upload=result.uploadId;
        result.partSize=PART;
        result.receivedParts=parts(space,upload).stream().map(Piece::n).toList();
        var file=get(space,upload);
        result.blobId=file.ready()?upload:null;
        if(file.ready()) {
            restoreCharge(space,upload);
            // A second delivery or a new revision can be assembling a new reference to this blob.
            PersonalExpiryRepository.pin(db,space,upload);
        }
    }
    LibraryModels.Part put(String space,String upload,int n,byte[] bytes) {
        var file=get(space,upload);
        long remaining=file.size()-(long)n*PART;
        check(n>=0 && remaining>0 && bytes.length==Math.min(PART,remaining),"分段长度或序号不符",400);
        var hash=sha(bytes);
        var old=db.queryForList("SELECT sha256 FROM kb_personal_part WHERE space_id=? AND upload_id=? AND part_no=?",String.class,space,upload,n);
        if (!old.isEmpty()) { check(old.get(0).equals(hash),"分段内容不一致",409); }
        else {
            check(!file.ready(),"文件已封存",409);
            String key=storage.getPrefix()+"/personal/"+space+"/"+upload+"/"+n+"-"+hash;
            var result=objects.put(file.bucket(),key,bytes,"application/octet-stream");
            db.update("INSERT INTO kb_personal_part(space_id,upload_id,part_no,sha256,object_key,version_id) VALUES(?,?,?,?,?,?)",
                    space,upload,n,hash,key,result.versionId());
        }
        return new LibraryModels.Part(n,hash);
    }
    private byte[] load(Upload file,Piece part) {
        try (var input=objects.open(file.bucket(),part.key(),part.version())) {
            byte[] bytes=input.readNBytes(PART+1);
            check(bytes.length<=PART && sha(bytes).equals(part.hash()),"分段验证失败",409);
            return bytes;
        } catch (IOException ex) { throw new ServiceException("读取分段失败",503); }
    }
    LibraryModels.Completed complete(String space,String id,Long quota) {
        var file=get(space,id);
        if (!file.ready()) {
            if(quota!=null) { check(number(usage(space,quota).usedBytes())<=quota-file.size(),"个人空间容量不足",409); }
            var digest=digest();
            long length=0;
            for (var part: parts(space,id)) {
                check(part.n()==length/PART,"分段不完整",409);
                byte[] b=load(file,part);
                if (length==0 && Set.of("PDF","PREVIEW").contains(file.purpose())) {
                    check("application/pdf".equals(file.mime()) && new String(b,0,Math.min(5,b.length),StandardCharsets.US_ASCII).equals("%PDF-"),"不是 PDF 文件",400);
                }
                digest.update(b); length+=b.length;
            }
            check(length==file.size(),"分段尚未全部到齐",409);
            check(HexFormat.of().formatHex(digest.digest()).equals(file.hash()),"文件摘要不匹配，请使用新操作重新上传",409);
            db.update("UPDATE kb_personal_upload SET completed_at=NOW(3) WHERE space_id=? AND upload_id=?",space,id);
        } else {
            restoreCharge(space,id);
        }
        return new LibraryModels.Completed(id,""+file.size(),file.hash());
    }
    Upload require(String space,String id,String purpose) {
        var file=get(space,id);
        check(file.ready() && file.purpose().equals(purpose),"附件未完成或用途错误",409);
        return file;
    }
    void reference(String space,String blob,String kind,String id,String purpose) {
        require(space,blob,purpose);
        link(space,blob,kind,id);
    }

    /** Optional wire metadata must describe the verified object. Older clients send only blobId. */
    void referenceDraftPart(String space,String draft,JsonNode descriptor,String purpose) {
        String blob=LibraryData.id(descriptor.path("blobId").asString(null));
        var stored=require(space,blob,purpose);
        if (descriptor.has("sha256")) {
            check(stored.hash().equalsIgnoreCase(descriptor.path("sha256").asString(null)),
                    "手稿文件摘要与已上传文件不符",409);
        }
        if (descriptor.has("size")) {
            check(Long.toString(stored.size()).equals(descriptor.path("size").asString(null)),
                    "手稿文件大小与已上传文件不符",409);
        }
        link(space,blob,"draft",draft);
    }

    void syncEdition(String space,LibraryModels.Edition e) {
        PersonalExpiryRepository.detach(db,space,e.editionId,false);
        for(var f:e.files) {
            if(f.blobId()!=null) { reference(space,f.blobId(),"edition",e.editionId,purpose(f)); }
        }
    }

    static String purpose(LibraryModels.Slot file) {
        return file.mimeType() == null || "application/pdf".equalsIgnoreCase(file.mimeType()) ? "PDF" : "ASSET";
    }

    void releaseDelivery(String space, String deliveryId) {
        // The edition acquired the files in this same transaction. No second quota charge.
        db.update("DELETE FROM kb_personal_ref WHERE space_id=? AND kind='inbox' AND record_id=?",space,deliveryId);
    }

    PersonalLibraryService.FileStream inbox(String space, String deliveryId, LibraryModels.Slot slot) {
        // Inbox-only references do not grant access through the legacy /files endpoint.
        check(db.queryForObject("""
                SELECT COUNT(*) FROM kb_personal_ref WHERE space_id=? AND kind='inbox'
                    AND record_id=? AND upload_id=?
                """, Long.class, space, deliveryId, slot.blobId()) == 1, "收件文件不可用", 404);
        var file = require(space, slot.blobId(), purpose(slot));
        check(file.hash().equals(slot.sha256()), "收件文件已变化", 409);
        return stream(space, file);
    }

    // Under the owner lock, charge a cleared object before deduplication or direct blob reuse.
    // A failed quota check leaves the credit intact. The enclosing transaction covers the link.
    private void restoreCharge(String space,String blob) {
        record Charge(Long quota,long bytes) {}
        var charging=db.query("""
            SELECT s.quota_bytes,u.bytes_total FROM kb_personal_record m
            JOIN kb_personal_space s ON s.space_id=m.space_id
            JOIN kb_personal_upload u ON u.space_id=m.space_id AND u.upload_id=m.record_id
            WHERE m.space_id=? AND m.record_id=? AND m.kind='unbilled'
            """,(rs,n)->new Charge(rs.getObject(1,Long.class),rs.getLong(2)),space,blob);
        if (charging.isEmpty()) { return; }
        var charge=charging.get(0);
        if (charge.quota()!=null) {
            check(number(usage(space,charge.quota()).usedBytes())<=charge.quota()-charge.bytes(),"个人空间容量不足",409);
        }
        db.update("DELETE FROM kb_personal_record WHERE space_id=? AND record_id=? AND kind='unbilled'",space,blob);
    }
    private void link(String space,String blob,String kind,String id) {
        restoreCharge(space,blob);
        db.update("INSERT INTO kb_personal_ref(space_id,upload_id,kind,record_id) VALUES(?,?,?,?) ON DUPLICATE KEY UPDATE kind=VALUES(kind)",space,blob,kind,id);
        if ("edition".equals(kind)) {
            db.update("DELETE FROM kb_personal_record WHERE space_id=? AND kind='removed' AND record_id=?",space,blob);
        }
    }

    // A recycled file cannot be fetched using an old blob ID. Another active copy can still share it.
    private boolean activeReference(String space,String id) {
        return db.queryForObject("""
            SELECT EXISTS(
                SELECT 1 FROM kb_personal_ref r
                JOIN kb_personal_record d ON d.space_id=r.space_id AND d.kind=r.kind AND d.record_id=r.record_id
                LEFT JOIN kb_personal_record p ON d.kind IN ('draft','edition') AND p.space_id=d.space_id
                    AND p.kind='item' AND p.record_id=JSON_UNQUOTE(JSON_EXTRACT(d.payload,'$.itemId'))
                WHERE r.space_id=? AND r.upload_id=?
                    AND COALESCE(JSON_UNQUOTE(JSON_EXTRACT(d.payload,'$.trashedAt')),'null')='null'
                    AND COALESCE(JSON_UNQUOTE(JSON_EXTRACT(d.payload,'$.retentionState')),'null')<>'RECYCLED'
                    AND (d.kind='item' OR (d.kind IN ('draft','edition') AND p.record_id IS NOT NULL
                        AND COALESCE(JSON_UNQUOTE(JSON_EXTRACT(p.payload,'$.trashedAt')),'null')='null'))
            )
            """,Integer.class,space,id)==1;
    }

    PersonalLibraryService.FileStream download(String space,String id) {
        Upload file=get(space,id);
        check(file.ready() && activeReference(space,id),"找不到已关联的私人文件",404);
        return stream(space, file);
    }

    private PersonalLibraryService.FileStream stream(String space, Upload file) {
        var pieces=parts(space,file.id());
        return new PersonalLibraryService.FileStream(file.mime(),file.size(),file.hash(),
                out->{for(var p:pieces) { out.write(load(file,p)); }});
    }
    LibraryModels.Usage usage(String space,Long quota) {
        var data=db.queryForMap("""
            SELECT COALESCE(SUM(u.bytes_total),0) used,
             COALESCE(SUM(IF(x.linked>0 AND x.active=0,u.bytes_total,0)),0) trash
            FROM kb_personal_upload u LEFT JOIN (
                SELECT r.upload_id,COUNT(*) linked,
                 SUM(IF(COALESCE(JSON_UNQUOTE(JSON_EXTRACT(d.payload,'$.trashedAt')),'null')='null'
                     AND COALESCE(JSON_UNQUOTE(JSON_EXTRACT(p.payload,'$.trashedAt')),'null')='null'
                     AND COALESCE(JSON_UNQUOTE(JSON_EXTRACT(d.payload,'$.retentionState')),'null')<>'RECYCLED',1,0)) active
                FROM kb_personal_ref r INNER JOIN kb_personal_record d
                ON d.space_id=r.space_id AND d.kind=r.kind AND d.record_id=r.record_id
                LEFT JOIN kb_personal_record p ON d.kind IN ('draft','edition') AND p.space_id=d.space_id
                    AND p.kind='item' AND p.record_id=JSON_UNQUOTE(JSON_EXTRACT(d.payload,'$.itemId'))
                WHERE r.space_id=? GROUP BY r.upload_id
            ) x ON x.upload_id=u.upload_id
            WHERE u.space_id=? AND u.completed_at IS NOT NULL
              AND (x.linked>0 OR NOT EXISTS (SELECT 1 FROM kb_personal_record m
                WHERE m.space_id=u.space_id AND m.record_id=u.upload_id AND m.kind='unbilled'))
            """,space,space);
        return new LibraryModels.Usage(""+data.get("used"),quota==null?null:""+quota,""+data.get("trash"));
    }
}
