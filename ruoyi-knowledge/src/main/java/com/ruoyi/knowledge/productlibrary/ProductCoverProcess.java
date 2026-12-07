package com.ruoyi.knowledge.productlibrary;

import com.ruoyi.knowledge.storage.IKbAssetService;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.FileSystemUtils;

/** Runs the configured offline renderer only for a shelf version's already authorized MAIN asset. */
@Component
class ProductCoverProcess {
    static final String DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
    private static final Logger LOG = LoggerFactory.getLogger(ProductCoverProcess.class);
    private static final long MAX_SOURCE_BYTES = 128L * 1024 * 1024;
    private static final long MAX_DOCX_BYTES = 16L * 1024 * 1024;
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final Pattern SHA256 = Pattern.compile("[A-Fa-f0-9]{64}");
    private final IKbAssetService assets;
    private final Path python;
    private final Path script;
    private final Path cacheDirectory;
    private final Path workDirectory;

    ProductCoverProcess(IKbAssetService assets,
            @Value("${knowledge.product-library.cover-python:}") String python,
            @Value("${knowledge.product-library.cover-render-script:}") String script,
            @Value("${knowledge.product-library.cover-directory:}") String cacheDirectory,
            @Value("${knowledge.product-library.cover-work-directory:}") String workDirectory) {
        this.assets = assets;
        this.python = absolutePath(python);
        this.script = absolutePath(script);
        this.cacheDirectory = absolutePath(cacheDirectory);
        this.workDirectory = absolutePath(workDirectory);
    }

    boolean supports(ProductLibraryRows.CoverSource source) {
        if (source == null || source.assetId() <= 0 || source.size() <= 0 || source.size() > MAX_SOURCE_BYTES
                || source.sha256() == null || !SHA256.matcher(source.sha256()).matches()) {
            return false;
        }
        String type = ProductCoverRasterizer.mimeType(source.contentType());
        if (DOCX.equals(type) && source.size() > MAX_DOCX_BYTES) {
            return false;
        }
        return switch (type) {
            case DOCX, "text/html", "application/xhtml+xml", "application/zip", "application/x-zip-compressed" ->
                    python != null && Files.isRegularFile(python) && Files.isExecutable(python)
                    && script != null && Files.isRegularFile(script) && Files.isReadable(script)
                    && cacheDirectory != null && Files.isDirectory(cacheDirectory) && Files.isWritable(cacheDirectory)
                    && workDirectory != null && Files.isDirectory(workDirectory) && Files.isWritable(workDirectory);
            default -> false;
        };
    }

    boolean generate(String workId, String versionId, ProductLibraryRows.CoverSource source) {
        if (!supports(source) || workId == null || !IDENTIFIER.matcher(workId).matches()
                || versionId == null || !IDENTIFIER.matcher(versionId).matches()) {
            return false;
        }
        Path job = null;
        Process process = null;
        try {
            job = Files.createTempDirectory(workDirectory, "cover-");
            Path localSource = Files.createTempFile(job, "source-", ".bin");
            if (!copyVerified(source, localSource)) {
                return false;
            }
            var builder = new ProcessBuilder(python.toString(), script.toString(), "--job", workId, versionId,
                    source.sha256().toLowerCase(Locale.ROOT), localSource.toString(),
                    ProductCoverRasterizer.mimeType(source.contentType()), "--cache", cacheDirectory.toString(),
                    "--evidence", job.toString());
            builder.directory(job.toFile());
            builder.environment().put("TMPDIR", job.toString());
            builder.redirectOutput(ProcessBuilder.Redirect.DISCARD);
            builder.redirectError(ProcessBuilder.Redirect.DISCARD);
            process = builder.start();
            process.getOutputStream().close();
            return process.waitFor(65, TimeUnit.SECONDS) && process.exitValue() == 0;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        } catch (IOException | RuntimeException failure) {
            LOG.debug("Offline shelf cover generation failed ({})", failure.getClass().getSimpleName());
            return false;
        } finally {
            if (process != null && process.isAlive()) {
                var descendants = process.descendants().toList();
                process.destroyForcibly();
                descendants.forEach(ProcessHandle::destroyForcibly);
            }
            if (job != null) {
                try {
                    FileSystemUtils.deleteRecursively(job);
                } catch (IOException cleanupFailure) {
                    LOG.warn("Could not remove private shelf cover scratch");
                }
            }
        }
    }

    private boolean copyVerified(ProductLibraryRows.CoverSource source, Path destination) throws IOException {
        MessageDigest hash;
        try {
            hash = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 unavailable", unavailable);
        }
        try (var input = assets.openProductCoverSource(source.assetId());
                var output = Files.newOutputStream(destination, StandardOpenOption.WRITE)) {
            long remaining = source.size();
            byte[] buffer = new byte[16 * 1024];
            while (remaining > 0) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new InterruptedIOException();
                }
                int count = input.read(buffer, 0, (int) Math.min(remaining, buffer.length));
                if (count <= 0) {
                    return false;
                }
                hash.update(buffer, 0, count);
                output.write(buffer, 0, count);
                remaining -= count;
            }
            return input.read() == -1 && HexFormat.of().formatHex(hash.digest()).equalsIgnoreCase(source.sha256());
        }
    }

    private static Path absolutePath(String configured) {
        if (configured == null || configured.isBlank()) {
            return null;
        }
        try {
            Path path = Path.of(configured);
            return path.isAbsolute() ? path.normalize() : null;
        } catch (InvalidPathException invalid) {
            return null;
        }
    }
}
