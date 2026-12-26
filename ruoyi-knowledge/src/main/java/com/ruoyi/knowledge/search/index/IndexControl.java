package com.ruoyi.knowledge.search.index;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.function.BooleanSupplier;

/** No filesystem opt-in outside the service profile. An explicit enabled flag keeps its original path. */
final class IndexControl {
    enum Mode { OFF, PILOT, RUN }
    static final Path PRODUCTION=Path.of("/data/kb-search/scan-v1.properties");
    final Path cursor;
    final boolean explicit;
    final boolean managed;
    private final BooleanSupplier pressure;

    static IndexControl choose(boolean enabled,boolean production,Path file) {
        boolean managed=production && !enabled;
        return new IndexControl(enabled,managed,managed ? PRODUCTION:file,new LoadCheck());
    }

    IndexControl(boolean explicit,boolean managed,Path cursor,BooleanSupplier pressure) {
        this.explicit=explicit;
        this.managed=managed;
        this.cursor=cursor.toAbsolutePath().normalize();
        this.pressure=pressure;
    }

    Mode mode() {
        if (explicit) { return Mode.RUN; }
        if (!managed) { return Mode.OFF; }
        Path mode=cursor.resolveSibling("index.mode");
        try {
            if (!trustedDirectory()) { return Mode.OFF; }
            var attrs=Files.readAttributes(mode,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
            if (!attrs.isRegularFile() || attrs.size()>7) { return Mode.OFF; }
            try (var stream=Files.newInputStream(mode,LinkOption.NOFOLLOW_LINKS)) {
                return switch (new String(stream.readNBytes(8),StandardCharsets.US_ASCII)) {
                    case "PILOT", "PILOT\n", "PILOT\r\n" -> Mode.PILOT;
                    case "RUN", "RUN\n", "RUN\r\n" -> Mode.RUN;
                    default -> Mode.OFF;
                };
            }
        } catch (IOException | SecurityException e) {
            return Mode.OFF;
        }
    }

    boolean trustedDirectory() throws IOException {
        return !managed || cursor.getParent().toRealPath().equals(cursor.getParent());
    }

    boolean busy() { return pressure.getAsBoolean(); }

    // MXBean CPU load is measured since the previous call. Sampling it per document gives spurious spikes.
    private static final class LoadCheck implements BooleanSupplier {
        private long checked;
        private boolean busy;
        public boolean getAsBoolean() {
            long now=System.nanoTime();
            if (checked==0 || now-checked>=250_000_000L) {
                busy=underPressure();
                checked=now;
            }
            return busy;
        }
    }

    private static boolean underPressure() {
        var heap=ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
        if (heap.getMax()>0 && heap.getUsed()>=heap.getMax()*.82) { return true; }
        var system=ManagementFactory.getOperatingSystemMXBean();
        if (system instanceof com.sun.management.OperatingSystemMXBean metrics) {
            double cpu=metrics.getCpuLoad();
            if (cpu>=0) { return cpu>=.80 || metrics.getProcessCpuLoad()>=.70; }
        }
        return system.getSystemLoadAverage()>system.getAvailableProcessors()*1.25;
    }
}
