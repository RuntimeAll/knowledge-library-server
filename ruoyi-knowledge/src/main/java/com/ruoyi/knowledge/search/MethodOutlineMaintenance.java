package com.ruoyi.knowledge.search;

import com.ruoyi.knowledge.search.MethodTeachingRules.Catalog;
import com.ruoyi.knowledge.search.MethodTeachingRules.Link;
import com.ruoyi.knowledge.search.MethodTeachingRules.Place;
import com.ruoyi.knowledge.search.MethodTeachingRules.Term;
import com.ruoyi.knowledge.search.index.SearchIndex;
import jakarta.annotation.PreDestroy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Profile;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

/** Materialized teaching evidence, not a second curriculum. No question or model calls. */
@Service
@Profile({"knowledge-v2", "task-center-local"})
public final class MethodOutlineMaintenance {
    private static final Logger LOG = LoggerFactory.getLogger(MethodOutlineMaintenance.class);
    private static final int BATCH = 32;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r,"kb-method-outline");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });
    private final AtomicBoolean dirty = new AtomicBoolean(true);
    private long after;
    private long nextScan;
    private Catalog catalog;

    public MethodOutlineMaintenance(DataSource source) {
        jdbc = new JdbcTemplate(source);
        jdbc.setQueryTimeout(5);
        transaction = new TransactionTemplate(new DataSourceTransactionManager(source));
        transaction.setTimeout(10);
    }

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        worker.scheduleWithFixedDelay(this::tick, 5, 5, TimeUnit.SECONDS);
    }

    @PreDestroy
    public void stop() { worker.shutdownNow(); }

    @TransactionalEventListener
    public void changed(SearchIndex.Changed event) {
        if ("METHOD".equals(event.kind()) || "KP".equals(event.kind())) { dirty.set(true); }
    }

    // One page per turn; concurrent commits coalesce. Restart and periodic sweeps heal lost events.
    void tick() {
        long now = System.nanoTime();
        if (catalog == null && now < nextScan && !dirty.get()) { return; }
        try {
            if (catalog == null) {
                dirty.set(false);
                after = 0;
                catalog = readCatalog();
            }
            List<Term> methods = jdbc.query("""
                SELECT m.id,r.definition_version,m.subject,m.method_code,r.name
                FROM kb_method m JOIN kb_method_revision r ON m.id=r.method_id
                WHERE m.id>? AND m.status='ACTIVE' AND r.review_status='VERIFIED'
                  AND NOT EXISTS (SELECT 1 FROM kb_method_revision r2 WHERE r2.method_id=m.id
                      AND r2.review_status='VERIFIED' AND r2.definition_version>r.definition_version)
                ORDER BY m.id LIMIT ?
                """, (rs,i) -> new Term(rs.getLong(1),rs.getInt(2),rs.getString(3),rs.getString(4),rs.getString(5)),
                after, BATCH);
            transaction.executeWithoutResult(tx -> sync(methods));
            if (methods.size() == BATCH) {
                after = methods.get(methods.size()-1).id();
            } else {
                catalog = null;
                nextScan = now + TimeUnit.MINUTES.toNanos(15);
            }
        } catch (RuntimeException ex) {
            catalog = null;
            nextScan = now + TimeUnit.MINUTES.toNanos(1);
            LOG.warn("Method teaching evidence deferred ({})",ex.getClass().getSimpleName());
        }
    }

    private Catalog readCatalog() {
        Catalog result = new Catalog();
        jdbc.query("""
             SELECT o.id,o.row_version,n.id,n.row_version,o.subject,n.title,k.id,k.row_version,k.name
             FROM kb_outline o JOIN kb_outline_node n ON n.outline_id=o.id
             LEFT JOIN kb_outline_node_kp nk ON nk.node_id=n.id
             LEFT JOIN kb_kp k ON k.id=nk.kp_id AND k.subject=o.subject
             WHERE o.status='CONFIRMED' AND o.catalog_kind='TEXTBOOK'
             AND EXISTS (SELECT 1 FROM kb_method m WHERE m.subject=o.subject AND m.status='ACTIVE')
             ORDER BY n.id,k.id
             """, rs -> {
                long last = -1;
                while (rs.next()) {
                    long book=rs.getLong(1), bv=rs.getLong(2), node=rs.getLong(3), nv=rs.getLong(4);
                    String subject=rs.getString(5), title=rs.getString(6);
                    if (last != node) { result.add(new Place(book,bv,node,nv,subject,title,null,null,null)); }
                    last = node;
                    if (rs.getObject(7)!=null) { result.add(new Place(book,bv,node,nv,subject,title,
                            rs.getLong(7),rs.getLong(8),rs.getString(9))); }
                }
                return null;
             });
        return result;
    }

    private record Key(long id, int version, long node) {}
    private record Proof(long book, long bv, long nv, Long kp, Long kv, String evidence) {}

    // Independently reviewed positions have their own revision proof. MethodPositions checks
    // every stamp on read. An automatic title sweep must never delete or rewrite that evidence.
    static boolean reviewed(String evidence) {
        return evidence != null && evidence.startsWith("growth:v1:");
    }

    private void sync(List<Term> methods) {
        if (methods.isEmpty()) { return; }
        Map<Key,Proof> stored = new HashMap<>();
        String marks = String.join(",", Collections.nCopies(methods.size(),"?"));
        jdbc.query("""
            SELECT method_id,definition_version,node_id,outline_id,outline_version,node_version,kp_id,kp_version,evidence
            FROM kb_method_outline_node WHERE method_id IN (
            """+marks+")", rs -> {
                Key key=new Key(rs.getLong(1),rs.getInt(2),rs.getLong(3));
                stored.put(key,new Proof(rs.getLong(4),rs.getLong(5),rs.getLong(6),
                    rs.getObject(7,Long.class),rs.getObject(8,Long.class),rs.getString(9)));
            }, methods.stream().map(Term::id).toArray());
        List<Object[]> writes = new ArrayList<>();
        for (Term t : methods) {
            for (Link link : catalog.match(t)) {
                Place p=link.place();
                Proof proof=new Proof(p.book(),p.bookVersion(),p.nodeVersion(),p.kp(),p.kpVersion(),link.evidence());
                Proof previous = stored.remove(new Key(t.id(),t.version(),p.node()));
                if (previous != null && reviewed(previous.evidence())) { continue; }
                if (!proof.equals(previous)) {
                    writes.add(new Object[]{t.id(),t.version(),p.node(),p.book(),p.bookVersion(),p.nodeVersion(),
                        p.kp(),p.kpVersion(),link.evidence()});
                }
            }
        }
        if (!writes.isEmpty()) { jdbc.batchUpdate("""
            INSERT INTO kb_method_outline_node
            (method_id,definition_version,node_id,outline_id,outline_version,node_version,kp_id,kp_version,evidence)
            VALUES (?,?,?,?,?,?,?,?,?) AS incoming ON DUPLICATE KEY UPDATE
            outline_id=IF(kb_method_outline_node.evidence LIKE 'growth:v1:%',kb_method_outline_node.outline_id,incoming.outline_id),
            outline_version=IF(kb_method_outline_node.evidence LIKE 'growth:v1:%',kb_method_outline_node.outline_version,incoming.outline_version),
            node_version=IF(kb_method_outline_node.evidence LIKE 'growth:v1:%',kb_method_outline_node.node_version,incoming.node_version),
            kp_id=IF(kb_method_outline_node.evidence LIKE 'growth:v1:%',kb_method_outline_node.kp_id,incoming.kp_id),
            kp_version=IF(kb_method_outline_node.evidence LIKE 'growth:v1:%',kb_method_outline_node.kp_version,incoming.kp_version),
            evidence=IF(kb_method_outline_node.evidence LIKE 'growth:v1:%',kb_method_outline_node.evidence,incoming.evidence)
            """, writes); }
        // Never delete a newer version from a concurrent sweep or historical versions.
        Set<Key> current = new HashSet<>();
        for (Term t : methods) { current.add(new Key(t.id(),t.version(),0)); }
        var obsolete = stored.keySet().stream().filter(k -> !reviewed(stored.get(k).evidence()))
                .filter(k -> current.contains(new Key(k.id,k.version,0)))
                .map(k -> new Object[]{k.id,k.version,k.node}).toList();
        if (!obsolete.isEmpty()) { jdbc.batchUpdate("""
            DELETE FROM kb_method_outline_node WHERE method_id=? AND definition_version=? AND node_id=? AND evidence NOT LIKE 'growth:v1:%'
            """, obsolete); }
    }
}
