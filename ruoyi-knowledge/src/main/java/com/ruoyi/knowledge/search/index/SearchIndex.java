package com.ruoyi.knowledge.search.index;

import jakarta.annotation.PreDestroy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.sql.DataSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

/** Public IDs only. The caller authorizes and rechecks each question, scope and current solution. */
@Service
public class SearchIndex {
    public record Hit(long questionId,String partKey,String sourceVersion,String channel,double score) {}
    public record Recall(List<Hit> hits,List<String> gaps,boolean limited) {
        public Recall {
            hits=List.copyOf(hits);
            gaps=List.copyOf(gaps);
        }
    }
    public record Changed(String kind,long id) {
        public Changed {
            IndexSource.Kind.valueOf(kind);
            if (id<=0) { throw new IllegalArgumentException("positive id required"); }
        }
    }

    private final IndexWorker worker;
    private final IndexRecall engine;
    private final long delay;
    private final long timeout;
    private final ThreadPoolExecutor pool=new ThreadPoolExecutor(4,4,30,TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(12),job->{
        Thread t=new Thread(job,"kb-candidate");t.setDaemon(true);return t;
    });

    @Autowired
    public SearchIndex(DataSource source,ObjectProvider<SearchEmbedding> provider,Environment environment,
            @Value("${knowledge.search.index.enabled:false}") boolean enabled,
            @Value("${knowledge.search.index.batch-size:32}") int size,
            @Value("${knowledge.search.index.delay-ms:2500}") long delay,
            @Value("${knowledge.search.index.timeout-ms:800}") long timeout,
            @Value("${knowledge.search.index.cursor:work/kb-search/scan-v1.properties}") String file) {
        this(source,provider.getIfAvailable(LocalVectors::new),size,delay,timeout,
                IndexControl.choose(enabled,environment.acceptsProfiles(Profiles.of("knowledge-v2")),Path.of(file)));
    }

    SearchIndex(DataSource source,SearchEmbedding model,boolean enabled,int size,long delay,long timeout,Path file) {
        this(source,model,size,delay,timeout,IndexControl.choose(enabled,false,file));
    }

    private SearchIndex(DataSource source,SearchEmbedding model,int size,long delay,long timeout,IndexControl control) {
        var postings=new LocalVectors.Postings();
        var batch=new JdbcTemplate(source);
        batch.setQueryTimeout(5);
        var tx=new TransactionTemplate(new DataSourceTransactionManager(source));
        tx.setTimeout(6);
        worker=new IndexWorker(new IndexLedger(batch,tx,model,postings),size,control);
        var db=new JdbcTemplate(source);
        db.setQueryTimeout(1);
        engine=new IndexRecall(db,model,postings);
        this.delay=delay;
        this.timeout=Math.max(20,Math.min(2000,timeout));
        pool.allowCoreThreadTimeOut(true);
    }

    @EventListener(ApplicationReadyEvent.class)
    public void start() { worker.start(delay); }

    @TransactionalEventListener
    public void changed(Changed notice) { worker.enqueue(notice); }

    @PreDestroy
    public void close() { worker.stop();pool.shutdownNow(); }

    /** Independent budgets keep a slow vector provider from hiding the full-text route. */
    public Recall recall(String text,int limit) {
        if (text==null || text.isBlank() || limit<1) { return new Recall(List.of(),List.of(),false); }
        int n=Math.min(96,limit);
        String query=text.substring(0,text.offsetByCodePoints(0,Math.min(text.codePointCount(0,text.length()),200)));
        long deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(timeout);
        Future<Recall> full=submit(()->engine.full(query,n));
        Future<Recall> vector=submit(()->engine.vector(query,n));
        Recall a=await(full,deadline,"FULLTEXT");
        Recall b=await(vector,deadline,"VECTOR");
        var hits=new ArrayList<>(a.hits());
        hits.addAll(b.hits());
        var gaps=new ArrayList<>(a.gaps());
        gaps.addAll(b.gaps());
        if (!worker.ready()) { gaps.add(worker.active() ? "INDEX_WARMING" : "INDEX_WORKER_DISABLED"); }
        if (hits.isEmpty() && gaps.isEmpty()) { gaps.add("INDEX_NO_MATCH"); }
        return new Recall(hits,gaps,a.limited()||b.limited()||limit>n||query.length()!=text.length());
    }

    private Future<Recall> submit(Callable<Recall> action) {
        try { return pool.submit(action); }
        catch (RejectedExecutionException busy) { return null; }
    }
    static Recall await(Future<Recall> f,long deadline,String channel) {
        if (f==null) { return new Recall(List.of(),List.of(channel+"_BUSY"),true); }
        try { return f.get(Math.max(0,deadline-System.nanoTime()),TimeUnit.NANOSECONDS); }
        catch (TimeoutException slow) {
            f.cancel(true);
            return new Recall(List.of(),List.of(channel+"_TIMEOUT"),true);
        } catch (InterruptedException stop) {
            f.cancel(true);
            Thread.currentThread().interrupt();
            return new Recall(List.of(),List.of(channel+"_INTERRUPTED"),true);
        } catch (ExecutionException|CancellationException failed) {
            return new Recall(List.of(),List.of(channel+"_UNAVAILABLE"),true);
        }
    }
}
