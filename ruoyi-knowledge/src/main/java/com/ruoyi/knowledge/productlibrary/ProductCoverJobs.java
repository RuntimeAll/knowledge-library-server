package com.ruoyi.knowledge.productlibrary;

import jakarta.annotation.PreDestroy;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;

@Component
class ProductCoverJobs {
    private static final int MAX_FAILURES = 128;
    private static final long RETRY_DELAY_NANOS = TimeUnit.MINUTES.toNanos(5);
    private final ProductCoverProcess process;
    private final ProductCoverFiles files;
    private final Set<Key> active = new HashSet<>();
    private final LinkedHashMap<Key, Long> failed = new LinkedHashMap<>();
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(4), job -> {
                var thread = new Thread(job, "kb-shelf-cover");
                thread.setDaemon(true);
                return thread;
            });

    ProductCoverJobs(ProductCoverProcess process, ProductCoverFiles files) {
        this.process = process;
        this.files = files;
    }

    synchronized boolean pending(String workId, String versionId, ProductLibraryRows.CoverSource source) {
        if (!process.supports(source) || worker.isShutdown()) {
            return false;
        }
        var key = new Key(workId, versionId, source);
        Long previousFailure = failed.get(key);
        if (previousFailure != null && System.nanoTime() - previousFailure < RETRY_DELAY_NANOS) {
            return false;
        }
        failed.remove(key);
        if (active.add(key)) {
            try {
                worker.execute(() -> generate(key));
            } catch (RejectedExecutionException full) {
                active.remove(key);
            }
        }
        return true;
    }

    private void generate(Key key) {
        boolean usable = false;
        try {
            usable = exists(key) || (process.generate(key.workId(), key.versionId(), key.source()) && exists(key));
        } finally {
            synchronized (this) {
                active.remove(key);
                if (!usable && !worker.isShutdown()) {
                    if (failed.size() >= MAX_FAILURES) {
                        failed.remove(failed.keySet().iterator().next());
                    }
                    failed.put(key, System.nanoTime());
                }
            }
        }
    }

    private boolean exists(Key key) {
        return files.read(key.workId(), key.versionId(), key.source().sha256()) != null;
    }

    @PreDestroy
    void stop() {
        worker.shutdownNow();
        try {
            worker.awaitTermination(3, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private record Key(String workId, String versionId, ProductLibraryRows.CoverSource source) { }
}
