package com.ruoyi.knowledge.personallibrary;

import static com.ruoyi.knowledge.personallibrary.LibraryData.check;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Internal maintenance markers share the existing typed record table. Sequence zero means
 * no change to the client projection. A durable gc marker fences the upload before OSS I/O.
 */
@Repository
class PersonalExpiryRepository {
    private final JdbcTemplate db;
    PersonalExpiryRepository(DataSource source) { db = new JdbcTemplate(source); }

    static void pin(JdbcTemplate db, String space, String upload) {
        db.update("""
            INSERT INTO kb_personal_record(space_id,kind,record_id,row_version,changed_seq,payload)
            VALUES(?,'uploadPin',?,1,0,JSON_OBJECT('untilMs',?))
            ON DUPLICATE KEY UPDATE payload=VALUES(payload),row_version=row_version+1
            """, space, upload, Instant.now().plus(RetentionPolicy.GRACE).toEpochMilli());
    }

    static void detach(JdbcTemplate db, String space, String edition, boolean expired) {
        detachOwner(db,space,"edition",edition,expired);
    }
    static void detachOwner(JdbcTemplate db, String space, String kind, String key, boolean expired) {
        long after = (expired ? Instant.now() : Instant.now().plus(RetentionPolicy.GRACE)).toEpochMilli();
        db.update("""
            INSERT INTO kb_personal_record(space_id,kind,record_id,row_version,changed_seq,payload)
            SELECT space_id,'removed',upload_id,1,0,JSON_OBJECT('afterMs',?)
              FROM kb_personal_ref WHERE space_id=? AND kind=? AND record_id=?
            ON DUPLICATE KEY UPDATE payload=VALUES(payload)
            """, after, space, kind, key);
        db.update("DELETE FROM kb_personal_ref WHERE space_id=? AND kind=? AND record_id=?",space,kind,key);
    }

    void release(String space, String edition) { detach(db, space, edition, true); }

    /**
     * The final revision must independently attest that the cloud head has no remaining edits.
     * A missing baseline, a legacy preview or a conflict keeps the whole draft linked.
     */
    void releaseBlankDrafts(String space, Set<String> retired) {
        if (retired.isEmpty()) { return; }
        String bind=String.join(",",java.util.Collections.nCopies(retired.size(),"?"));
        var args=new java.util.ArrayList<String>();args.add(space);args.addAll(retired);
        var eligible=db.queryForList("""
            SELECT d.record_id FROM kb_personal_record d
            JOIN kb_personal_revision v ON d.space_id=v.space_id AND d.record_id=v.draft_id
              AND v.revision=CAST(JSON_UNQUOTE(JSON_EXTRACT(d.payload,'$.headRevision')) AS UNSIGNED)
            WHERE d.kind='draft' AND d.space_id=?
              AND JSON_UNQUOTE(JSON_EXTRACT(d.payload,'$.contentState')) IN ('EMPTY','CLEARED')
              AND JSON_UNQUOTE(JSON_EXTRACT(v.manifest,'$.contentState')) IN ('EMPTY','CLEARED')
              AND COALESCE(JSON_LENGTH(JSON_EXTRACT(v.manifest,'$.assets')),0)=0
              AND JSON_UNQUOTE(JSON_EXTRACT(d.payload,'$.conflict'))='false'
              AND COALESCE(JSON_UNQUOTE(JSON_EXTRACT(d.payload,'$.trashedAt')),'null')='null'
              AND NOT EXISTS (SELECT 1 FROM kb_personal_revision old
                  WHERE old.space_id=d.space_id AND old.draft_id=d.record_id AND old.preview_blob_id IS NOT NULL)
              AND JSON_UNQUOTE(JSON_EXTRACT(d.payload,'$.editionId')) IN (
            """ + bind + ")", String.class,args.toArray());
        for (var draft : eligible) {
            detachOwner(db,space,"draft",draft,true);
            db.update("""
                UPDATE kb_personal_revision SET manifest=JSON_SET(manifest,'$.retiredAtMs',?)
                WHERE space_id=? AND draft_id=?
                """,Instant.now().toEpochMilli(),space,draft);
        }
    }

    record Owner(long id, String space) { }
    record Pending(String space, String upload, String bucket, long size) { }

    List<Owner> next(long after) {
        return db.query("""
            SELECT owner_user_id,space_id FROM kb_personal_space s
            WHERE owner_user_id>? AND EXISTS (
              SELECT 1 FROM kb_personal_record r WHERE r.space_id=s.space_id AND r.kind IN ('retention','removed','gc'))
            ORDER BY owner_user_id LIMIT 8
            """, (r,n) -> new Owner(r.getLong(1),r.getString(2)), after);
    }

    /** Only released private references can enter this queue. Incomplete, shared and pinned uploads never qualify. */
    void fence(String space, Set<String> live, Instant now) {
        long time = now.toEpochMilli();
        var blobs = db.queryForList("""
            SELECT u.upload_id FROM kb_personal_record m
            JOIN kb_personal_upload u ON u.space_id=m.space_id AND u.upload_id=m.record_id
            WHERE m.space_id=? AND m.kind='removed' AND u.purpose IN ('PDF','BODY','ASSET','PREVIEW') AND u.completed_at IS NOT NULL
                AND CAST(JSON_EXTRACT(m.payload,'$.afterMs') AS UNSIGNED)<=?
                AND NOT EXISTS (SELECT 1 FROM kb_personal_ref r WHERE r.space_id=m.space_id AND r.upload_id=u.upload_id)
                AND NOT EXISTS (SELECT 1 FROM kb_personal_record p WHERE p.space_id=m.space_id
                  AND p.record_id=m.record_id AND (p.kind='gc' OR (p.kind='uploadPin'
                  AND CAST(JSON_EXTRACT(p.payload,'$.untilMs') AS UNSIGNED)>?)))
            ORDER BY m.record_id LIMIT 16
            """, String.class, space, time, time);
        for (String blob : blobs) {
            if (!live.contains(blob)) {
                db.update("""
                    INSERT INTO kb_personal_record(space_id,kind,record_id,row_version,changed_seq,payload)
                    VALUES(?,'gc',?,1,0,JSON_OBJECT('startedMs',?))
                    """, space, blob, time);
            }
        }
    }

    List<Pending> pending(String space) {
        return db.query("""
            SELECT u.upload_id,u.bucket_name,u.bytes_total FROM kb_personal_record m
            JOIN kb_personal_upload u ON u.space_id=m.space_id AND u.upload_id=m.record_id
            WHERE m.space_id=? AND m.kind='gc' AND u.purpose IN ('PDF','BODY','ASSET','PREVIEW') AND u.completed_at IS NOT NULL
                AND NOT EXISTS (SELECT 1 FROM kb_personal_ref r WHERE r.space_id=m.space_id AND r.upload_id=u.upload_id)
            ORDER BY m.record_id LIMIT 4
            """, (r,n) -> new Pending(space,r.getString(1),r.getString(2),r.getLong(3)), space);
    }

    /** Physical release updates used bytes unless already credited by explicit emptying. A rollback leaves a fenced, retryable target. */
    void finish(Pending file, int pieces) {
        String space=file.space(), blob=file.upload();
        check(pending(space).contains(file),"回收状态已变更",409);
        check(db.update("DELETE FROM kb_personal_part WHERE space_id=? AND upload_id=?",space,blob)==pieces,
                "清理前分段数量变化",409);
        check(db.update("""
                DELETE FROM kb_personal_upload WHERE space_id=? AND upload_id=? AND purpose IN ('PDF','BODY','ASSET','PREVIEW')
                AND NOT EXISTS (SELECT 1 FROM kb_personal_ref WHERE space_id=? AND upload_id=?)
                """,space,blob,space,blob)==1,"文件存在新引用",409);
        db.update("DELETE FROM kb_personal_record WHERE space_id=? AND record_id=? AND kind IN ('removed','uploadPin','unbilled')",
                space,blob);
        db.update("""
                UPDATE kb_personal_record SET kind='gcDone',row_version=row_version+1,
                  payload=JSON_SET(payload,'$.finishedMs',?,'$.bytes',?)
                WHERE space_id=? AND record_id=? AND kind='gc'
                """,Instant.now().toEpochMilli(),file.size(),space,blob);
    }
}
