package com.ruoyi.knowledge.search.index;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import com.ruoyi.knowledge.search.index.IndexSource.Doc;
import com.ruoyi.knowledge.search.index.IndexSource.Kind;

/** Only the rebuildable search document is writable. Source snapshots and claims use separate short transactions. */
final class IndexLedger {
    final JdbcTemplate db;
    private final IndexSource sources;
    private final TransactionTemplate tx;
    private final SearchEmbedding model;
    private final LocalVectors.Postings postings;
    private long warmId;
    private boolean filledPage;

    IndexLedger(JdbcTemplate db, TransactionTemplate tx, SearchEmbedding model, LocalVectors.Postings postings) {
        this.db=db;
        this.sources=new IndexSource(db);
        this.tx=tx;
        this.model=model;
        this.postings=postings;
    }

    // Bound the source page before joining. An all-current tail must not turn into a table scan.
    record Recent(long id,boolean repair) {}
    List<Recent> recent(long before,int pageSize) {
        return db.query("""
            SELECT q.id, CASE WHEN q.status='READY' AND q.content_kind='EXERCISE'
                            AND (h.current_revision_id IS NULL OR r.id IS NOT NULL)
                THEN d.id IS NULL OR d.state='RETIRED' OR d.model_version<>?
                      OR d.source_version<>IF(r.id IS NULL,CONCAT('v:',q.row_version),CONCAT('r:',r.id))
                ELSE d.id IS NOT NULL AND d.state<>'RETIRED' END AS repair
            FROM (SELECT id,row_version,status,content_kind FROM kb_question
                  WHERE id<=? ORDER BY id DESC LIMIT ?) q
            LEFT JOIN kb_question_content h ON h.public_question_id=q.id
            LEFT JOIN kb_question_content_revision r ON r.id=h.current_revision_id AND r.content_id=h.id
            LEFT JOIN kb_search_document d ON d.object_kind='QUESTION' AND d.object_id=q.id AND d.part_key=''
            ORDER BY q.id DESC
            """,(r,n)->new Recent(r.getLong(1),r.getBoolean(2)),model.version(),before,pageSize);
    }

    record Row(long id,String part,String version,byte[] hash,String model,String state) {}
    void refresh(Kind kind,long id) {
        tx.executeWithoutResult(t->{
            var docs=sources.read(kind,id,true);
            Map<String,Row> previous=new HashMap<>();
            db.query("""
                SELECT id,part_key,source_version,text_hash,model_version,state
                FROM kb_search_document WHERE object_kind=? AND object_id=? FOR UPDATE
                """,rs->{
                    var old=new Row(rs.getLong(1),rs.getString(2),rs.getString(3),rs.getBytes(4),rs.getString(5),rs.getString(6));
                    previous.put(old.part,old);
                },kind.name(),id);
            for (Doc doc:docs) { upsert(doc,previous.remove(doc.part())); }
            for (var old:previous.values()) {
                if (!old.state.equals("RETIRED")) {
                    db.update("""
                    UPDATE kb_search_document SET state='RETIRED', generation=generation+1, embedding=NULL,
                        batch_key=NULL,retry_at=NULL,last_error_code=NULL,search_text='' WHERE id=?
                    """, old.id);
                }
            }
        });
    }

    private void upsert(Doc doc,Row old) {
        String state=doc.text().isBlank() ? "NO_TEXT":"PENDING";
        if (old==null) {
            db.update("""
                INSERT INTO kb_search_document(object_kind,object_id,part_key,source_version,search_text,
                    text_hash,model_version,state) VALUES(?,?,?,?,?,?,?,?)
                """,doc.kind().name(),doc.id(),doc.part(),doc.version(),doc.text(),doc.hash(),model.version(),state);
            return;
        }
        boolean reuse=Arrays.equals(doc.hash(),old.hash) && old.model.equals(model.version()) && !old.state.equals("RETIRED");
        if (reuse && doc.version().equals(old.version)) { return; }
        if (reuse && old.state.equals("READY")) {
            db.update("UPDATE kb_search_document SET source_version=?,generation=generation+1 WHERE id=?",doc.version(),old.id);
        } else {
            db.update("""
                UPDATE kb_search_document SET source_version=?,search_text=?,text_hash=?,model_version=?,state=?,
                    generation=generation+1,embedding=NULL,batch_key=NULL,retry_at=NULL,last_error_code=NULL WHERE id=?
                """,doc.version(),doc.text(),doc.hash(),model.version(),state,old.id);
        }
    }

    record Claim(long id,String key,String source,long gen,String text,byte[] hash,String model,
                 Kind kind,long objectId,String part) {}
    private static final String OWNER="""
         WHERE id=? AND state='RUNNING' AND retry_at>NOW(3) AND batch_key=? AND source_version=?
             AND generation=? AND text_hash=? AND model_version=?
        """;
    // Equality on the leading key gives three bounded, ordered index ranges. NULL retry times
    // on new work must not permanently hide expired leases or due failures.
    static String claimSql(String state) {
        return """
            SELECT id,source_version,generation,search_text,text_hash,model_version,object_kind,object_id,part_key
            FROM kb_search_document FORCE INDEX (idx_search_pending)
            WHERE state=? AND model_version=? %s
            ORDER BY retry_at,id LIMIT ? FOR UPDATE SKIP LOCKED
            """.formatted("PENDING".equals(state) ? "" : "AND retry_at<=NOW(3)");
    }

    private int take(List<Claim> rows,String batch,String state,int limit) {
        if (limit<=0) { return 0; }
        var page=db.query(claimSql(state),(r,n)->new Claim(r.getLong(1),batch,r.getString(2),
                r.getLong(3),r.getString(4),r.getBytes(5),r.getString(6),Kind.valueOf(r.getString(7)),
                r.getLong(8),r.getString(9)),state,model.version(),limit);
        for (var row:page) {
            db.update("""
                UPDATE kb_search_document SET state='RUNNING',batch_key=?,retry_at=DATE_ADD(NOW(3),INTERVAL 120 SECOND)
                WHERE id=?
                """,batch,row.id);
        }
        rows.addAll(page);
        return page.size();
    }

    List<Claim> claim(int size) {
        return tx.execute(t->{
            String batch=UUID.randomUUID().toString();
            var rows=new ArrayList<Claim>();
            int recovered=Math.max(1,size/2), failed=Math.max(1,size/8);
            boolean moreExpired=take(rows,batch,"RUNNING",recovered)==recovered;
            boolean moreFailed=take(rows,batch,"FAILED",Math.min(failed,size-rows.size()))==failed;
            take(rows,batch,"PENDING",size-rows.size());
            // A state with spare work may take the remaining slots. Already claimed rows are not due again.
            if (moreExpired) { take(rows,batch,"RUNNING",size-rows.size()); }
            if (moreFailed) { take(rows,batch,"FAILED",size-rows.size()); }
            return rows;
        });
    }

    private void release(Claim owner) {
        // Only relinquish our unfinished claims. Publication, revision changes and new owners
        // change the state or batch key. A crashed connection still has the original lease timeout.
        db.update("""
            UPDATE kb_search_document SET retry_at=NOW(3)
            WHERE batch_key=? AND state='RUNNING' AND model_version=? AND retry_at>NOW(3)
            """,owner.key,owner.model);
    }

    /** Lock in the same order as refresh. A source can change before an event reaches this worker. */
    int finish(Claim row, byte[] vector) {
        if (!model.version().equals(row.model)) { return 0; }
        int updated=tx.execute(t->{
            var current=sources.read(row.kind,row.objectId,true);
            boolean live=current.stream().anyMatch(d->d.part().equals(row.part) &&
                    d.version().equals(row.source) && Arrays.equals(d.hash(),row.hash));
            if (!live) {
                refresh(row.kind,row.objectId);
                return 0;
            }
            if (vector==null) {
                return db.update("""
                    UPDATE kb_search_document SET state='FAILED',last_error_code='VECTOR_FAILED',
                      retry_at=DATE_ADD(NOW(3),INTERVAL 5 MINUTE)
                    """+OWNER,row.id,row.key,row.source,row.gen,row.hash,row.model);
            }
            return db.update("""
                UPDATE kb_search_document SET state='READY',embedding=?,retry_at=NULL,last_error_code=NULL
                """+OWNER,vector,row.id,row.key,row.source,row.gen,row.hash,row.model);
        });
        if (updated==1 && vector!=null) { postings.index(row.id,vector); }
        return updated;
    }

    String modelVersion() { return model.version(); }

    boolean hasBacklog() {
        return !db.queryForList("""
            SELECT id FROM kb_search_document WHERE state IN ('PENDING','RUNNING','FAILED')
            AND model_version=? LIMIT 1
            """,Long.class,model.version()).isEmpty();
    }

    int process(int size) { return process(size,()->true); }
    boolean filledPage() { return filledPage; }

    int process(int size,BooleanSupplier allowed) {
        if (!allowed.getAsBoolean()) { return 0; }
        int done=0;
        var work=claim(size);
        filledPage=work.size()==size;
        for (Claim c:work) {
            if (!allowed.getAsBoolean()) { release(c); break; }
            byte[] vector;
            try {
                if (!Arrays.equals(c.hash,IndexSource.digest(c.text))) { throw new IllegalStateException("hash mismatch"); }
                List<byte[]> known = db.query("""
                    SELECT embedding FROM kb_search_document WHERE model_version=? AND text_hash=? AND state='READY' LIMIT 1
                    """,(r,n)->r.getBytes(1),c.model,c.hash);
                vector=known.isEmpty()? LocalVectors.pack(model.encode(c.text)) : known.get(0);
                LocalVectors.unpack(vector);
            } catch (RuntimeException failed) {
                finish(c,null);
                continue;
            }
            if (!allowed.getAsBoolean()) { release(c); break; }
            done+=finish(c,vector);
        }
        return done;
    }

    /** Startup bootstrap and periodic catch-up consume bounded pages outside the request thread. */
    boolean warm(int max) {
        var repairs=new ArrayList<long[]>();
        var ids=db.query("""
            SELECT id,embedding,generation FROM kb_search_document WHERE id>? AND model_version=? AND state='READY'
            ORDER BY id LIMIT ?
            """,(r,n)->{
                long id=r.getLong(1);
                try { postings.index(id,r.getBytes(2)); }
                catch (IllegalArgumentException broken) { repairs.add(new long[]{id,r.getLong(3)}); }
                return id;
            },warmId,model.version(),max);
        for (long[] repair:repairs) {
            db.update("""
                UPDATE kb_search_document SET state='PENDING',generation=generation+1,embedding=NULL,
                    batch_key=NULL,retry_at=NULL,last_error_code='INVALID_VECTOR'
                WHERE id=? AND generation=? AND model_version=? AND state='READY'
                """,repair[0],repair[1],model.version());
        }
        warmId=ids.size()<max ? 0L : ids.get(ids.size()-1);
        return warmId==0;
    }
}
