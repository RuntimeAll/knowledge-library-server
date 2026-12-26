package com.ruoyi.knowledge.search.index;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Properties;
import java.util.Queue;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.ruoyi.knowledge.search.index.IndexControl.Mode;
import com.ruoyi.knowledge.search.index.IndexSource.Kind;

/** One worker. Only the cursor is local; queued documents and expiring claims are durable in MySQL. */
final class IndexWorker {
    private static final Logger LOG=LoggerFactory.getLogger(IndexWorker.class);
    private final IndexLedger ledger;
    private final IndexControl control;
    private final int size;
    private final Path path;
    private final Properties cursor=new Properties();
    private final Queue<SearchIndex.Changed> changed=new ArrayBlockingQueue<>(4096);
    private final AtomicBoolean started=new AtomicBoolean();
    private final ScheduledExecutorService runner=Executors.newSingleThreadScheduledExecutor(job->{
        Thread t=new Thread(job,"kb-search-discovery");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });
    private boolean warm;
    private volatile boolean active;
    private volatile boolean ready;
    private long nextPoll;
    private long nextScan;
    private boolean backlog;
    private boolean drainPending;
    private int drainTurns=-1;
    private int round;
    private int scanned;
    private static final int RECENT_PAGE=256;
    private static final int RECENT_LIMIT=2048;
    private int recentSeen;
    private long before=Long.MAX_VALUE;
    private long nextRecent;
    private boolean busy;

    IndexWorker(IndexLedger ledger,int size,Path file) {
        this(ledger,size,new IndexControl(true,false,file,()->false));
    }

    IndexWorker(IndexLedger ledger,int size,IndexControl control) {
        this.ledger=ledger;
        this.size=Math.min(16,Math.max(1,size));
        this.control=control;
        this.path=control.cursor;
        this.active=control.explicit;
    }

    void start(long delayMillis) {
        if ((!control.managed && !control.explicit) || !started.compareAndSet(false,true)) { return; }
        runner.scheduleWithFixedDelay(this::scheduled,0,control.managed ? 2500:Math.max(250,delayMillis),
                TimeUnit.MILLISECONDS);
    }

    private void scheduled() {
        try { tick(); }
        catch (RuntimeException|IOException e) {
            ready=false;
            nextPoll=System.currentTimeMillis()+30_000;
            LOG.warn("Search recovery delayed ({})",e.getClass().getSimpleName());
            try {
                if (!cursor.isEmpty()) {
                    cursor.setProperty("error",e.getClass().getSimpleName());
                    status("ERROR");
                }
            } catch (IOException | RuntimeException unavailable) {
                LOG.warn("Search cursor unavailable ({})",unavailable.getClass().getSimpleName());
            }
        }
    }

    void stop() { active=false; runner.shutdownNow(); }
    void enqueue(SearchIndex.Changed id) { if (active) { changed.offer(id); } }
    boolean active() { return active; }
    boolean ready() { return active && ready && changed.isEmpty(); }

    void tick() throws IOException { poll(System.currentTimeMillis()); }

    void poll(long now) throws IOException {
        Mode mode=control.mode();
        if (mode==Mode.OFF) {
            if (active || "BACKOFF".equals(cursor.getProperty("status"))) { pause(); }
            return;
        }
        if (now<nextPoll) { return; }
        load();
        cursor.setProperty("mode",mode.name());
        boolean pilot=mode==Mode.PILOT;
        active=!pilot;
        if (pilot && cursor.containsKey("pilotAt")) {
            if (!"PILOT_PAUSED".equals(cursor.getProperty("status"))) { status("PILOT_PAUSED"); }
            return;
        }
        boolean recentDue=!pilot && size>=4 && now>=nextRecent;
        if (!pilot && !recentDue && warm && !drainPending && changed.isEmpty() && now<nextScan) { return; }
        busy=false;
        if (control.busy()) {
            backoff(now);
            return;
        }
        if (pilot) {
            // Reserve the only trial before touching MySQL, even if a restart interrupts the trial.
            cursor.setProperty("pilotAt",Long.toString(now));
            status("PILOT_STARTED");
        }
        int budget=pilot ? Math.min(4,size):size;
        int intake=pilot ? budget : intakeBudget(budget);
        int events=pilot || intake==0 ? 0:drain(Math.max(1,intake/2),mode);
        int recent=recentDue && intake>=4 && allowed(mode) ? catchUp(now,intake/4,mode):0;
        boolean due=!complete() || now>=nextScan || pilot;
        scanned=0;
        if (events+recent<intake && due && allowed(mode)) {
            page(nextKind(),intake-events-recent,mode);
            if (complete()) { nextScan=now+60_000; }
        }
        if (stopBatch(now,mode)) { return; }
        int vectors=ledger.process(control.managed ? budget:Math.min(16,budget*2),()->allowed(mode));
        // Remember a saturated claim even when pressure interrupts this page before the next poll.
        drainPending=ledger.filledPage();
        if (stopBatch(now,mode)) { return; }
        if (!warm || due) { warm|=ledger.warm(control.managed ? budget:16); }
        backlog=ledger.hasBacklog();
        drainPending=backlog && drainPending;
        ready=!pilot && complete() && warm && !backlog && recentSeen==0;
        cursor.setProperty("events",Integer.toString(events));
        cursor.setProperty("recent",Integer.toString(recent));
        cursor.setProperty("scanned",Integer.toString(scanned));
        cursor.setProperty("vectors",Integer.toString(vectors));
        cursor.remove("error");
        status(pilot ? "PILOT_PAUSED" : ready ? "IDLE":"RUNNING");
    }

    private int intakeBudget(int budget) {
        if (drainTurns<0) {
            drainPending=ledger.hasBacklog();
            drainTurns=0;
        }
        if (!drainPending) {
            drainTurns=0;
            return budget;
        }
        // Most groups create several documents. Drain three pages first, then admit a small
        // slice of changes, recent questions and ordinary discovery even under sustained backlog.
        if (++drainTurns<4) { return 0; }
        drainTurns=0;
        return Math.min(4,budget);
    }

    // Restart at the newest IDs. Re-reading this small range is idempotent, including after a lost event.
    private int catchUp(long now,int limit,Mode mode) {
        int refreshed=0;
        var rows=ledger.recent(before,Math.min(RECENT_PAGE,RECENT_LIMIT-recentSeen));
        for (var row:rows) {
            if (row.repair()) {
                if (refreshed>=limit || !allowed(mode)) { return refreshed; }
                ledger.refresh(Kind.QUESTION,row.id());
                refreshed++;
            }
            before=row.id()-1;
            recentSeen++;
        }
        if (rows.size()<RECENT_PAGE || recentSeen>=RECENT_LIMIT || before<=0) {
            before=Long.MAX_VALUE;
            recentSeen=0;
            nextRecent=now+60_000;
        }
        return refreshed;
    }

    private void backoff(long now) throws IOException {
        nextPoll=now+30_000;
        ready=false;
        status("BACKOFF");
    }

    private boolean stopBatch(long now,Mode mode) throws IOException {
        if (allowed(mode)) { return false; }
        if (busy) { backoff(now); }
        else { pause(); }
        return true;
    }

    private int drain(int budget,Mode mode) {
        int n=0;
        while (n<budget && !changed.isEmpty() && allowed(mode)) {
            var notice=changed.element();
            ledger.refresh(Kind.valueOf(notice.kind()),notice.id());
            changed.remove();
            n++;
        }
        return n;
    }

    private boolean allowed(Mode mode) {
        if (busy || Thread.currentThread().isInterrupted() || control.mode()!=mode) { return false; }
        busy=control.busy();
        return !busy;
    }

    private void pause() throws IOException {
        active=false;
        ready=false;
        nextScan=0;
        nextRecent=0;
        before=Long.MAX_VALUE;
        recentSeen=0;
        if (!cursor.isEmpty() && Files.isDirectory(path.getParent())) { status("PAUSED"); }
    }

    private void load() throws IOException {
        if (!cursor.isEmpty()) { return; }
        Properties previous=new Properties();
        if (Files.exists(path,LinkOption.NOFOLLOW_LINKS)) {
            if (!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS)) { throw new IOException("invalid cursor"); }
            try (var in=Files.newInputStream(path,LinkOption.NOFOLLOW_LINKS)) { previous.load(in); }
        }
        if (ledger.modelVersion().equals(previous.getProperty("model"))) { cursor.putAll(previous); }
        if (previous.containsKey("pilotAt")) { cursor.put("pilotAt",previous.get("pilotAt")); }
        cursor.setProperty("model",ledger.modelVersion());
        round=control.managed ? (int)number("round"):0;
    }

    private boolean complete() {
        return Arrays.stream(Kind.values()).allMatch(k->cursor.containsKey(k.name()+".lastComplete"));
    }

    private Kind nextKind() {
        var kinds=Kind.values();
        for (int i=0;i<kinds.length;i++) {
            Kind key=kinds[(round+i)%kinds.length];
            if (complete() || !cursor.containsKey(key.name()+".lastComplete")) { return key; }
        }
        throw new IllegalStateException("no scan target");
    }

    private void page(Kind kind,int limit,Mode mode) {
        String key=kind.name();
        long previous=number(key), upper=number(key+".until");
        if (upper==0) {
            upper=ledger.db.queryForObject("SELECT COALESCE(MAX(id),0) FROM "+kind.table,Long.class);
            cursor.setProperty(key+".until",Long.toString(upper));
        }
        var ids=ledger.db.queryForList("SELECT id FROM "+kind.table+" WHERE id>? AND id<=? ORDER BY id LIMIT ?",
                Long.class,previous,upper,limit);
        for (long id:ids) {
            if (!allowed(mode)) { return; }
            ledger.refresh(kind,id);
            scanned++;
        }
        boolean last=ids.size()<limit || ids.get(ids.size()-1)>=upper;
        if (last && scanned<limit && allowed(mode)) {
            checkRemoved(kind,limit-scanned,mode);
        }
        cursor.setProperty("kind",key);
        cursor.setProperty(key,Long.toString(last ? 0L:ids.get(ids.size()-1)));
        if (last) {
            cursor.setProperty(key+".until","0");
            cursor.setProperty(key+".lastComplete",Long.toString(upper));
        }
        round=(kind.ordinal()+1)%Kind.values().length;
        cursor.setProperty("round",Integer.toString(round));
    }

    private void checkRemoved(Kind kind,int limit,Mode mode) {
        String key=kind.name()+".checked";
        var rows=ledger.db.query("""
            SELECT d.object_id,src.id FROM (
                SELECT DISTINCT object_id FROM kb_search_document
                WHERE object_kind=? AND object_id>? ORDER BY object_id LIMIT ?
            ) d LEFT JOIN %s src ON src.id=d.object_id ORDER BY d.object_id
            """.formatted(kind.table),(r,n)->new long[]{r.getLong(1),r.getLong(2)},kind.name(),number(key),limit);
        for (long[] row:rows) {
            if (!allowed(mode)) { return; }
            if (row[1]==0) {
                ledger.refresh(kind,row[0]);
                scanned++;
            }
        }
        cursor.setProperty(key,Long.toString(rows.size()<limit ? 0:rows.get(rows.size()-1)[0]));
    }

    private long number(String key) { return Long.parseLong(cursor.getProperty(key,"0")); }

    private void status(String state) throws IOException {
        if (!control.trustedDirectory()) { throw new IOException("unexpected cursor directory"); }
        cursor.setProperty("status",state);
        cursor.setProperty("updatedAt",Long.toString(System.currentTimeMillis()));
        cursor.setProperty("complete",Boolean.toString(complete()));
        cursor.setProperty("warm",Boolean.toString(warm));
        cursor.setProperty("backlog",Boolean.toString(backlog));
        cursor.setProperty("queued",Integer.toString(changed.size()));
        Path folder=control.managed ? path.getParent():Files.createDirectories(path.getParent());
        Path next=Files.createTempFile(folder,"kb-index-",".tmp");
        try {
            try (var out=Files.newOutputStream(next)) { cursor.store(out,"kb-search scan v1"); }
            Files.move(next,path,StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);
        } finally { Files.deleteIfExists(next); }
    }
}
