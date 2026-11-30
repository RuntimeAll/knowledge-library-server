package com.ruoyi.knowledge.pipeline;

import com.alibaba.fastjson2.JSON;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.review.KbCandidateProxy;
import com.ruoyi.knowledge.review.KbReviewLedger;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Repository;

/** Retained single-server repository. Atomic replacements, fsync and exclusive process ownership. */
@Repository
public class KbPipelineStore implements AutoCloseable {
    private final Path directory;
    private FileChannel channel;
    private FileLock lock;
    public KbPipelineStore(@Value("${knowledge.pipeline.directory:}") String directory) {
        this.directory = directory == null || directory.isBlank() ? null : Path.of(directory).toAbsolutePath().normalize();
    }
    public boolean configured() { return directory != null; }
    private synchronized void open() {
        if (directory == null || !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) { throw unavailable(); }
        if (lock != null && lock.isValid()) { return; }
        try {
            Path path = directory.resolve("owner.lock");
            if (Files.isSymbolicLink(path)) { throw unavailable(); }
            channel = FileChannel.open(path, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            lock = channel.tryLock();
            if (lock == null) { throw unavailable(); }
        } catch (IOException | java.nio.channels.OverlappingFileLockException error) { throw unavailable(); }
    }
    public synchronized PipelineModels.StoredJob get(String id) {
        open(); Path path = jobPath(id);
        return Files.exists(path, LinkOption.NOFOLLOW_LINKS) ? read(path, PipelineModels.StoredJob.class) : null;
    }
    public synchronized void save(PipelineModels.StoredJob job) { open(); write(jobPath(job.runId), job); }
    public synchronized List<String> ids(String owner) {
        open(); String prefix = "run-" + ownerHash(owner) + "-";
        try (var files = Files.list(directory)) {
            return files.map(p -> p.getFileName().toString()).filter(n -> n.startsWith(prefix) && n.endsWith(".job.json"))
                    .sorted().map(n -> n.substring(0, n.length() - 9)).toList();
        } catch (IOException error) { throw unavailable(); }
    }
    public synchronized KbCandidateProxy.Candidate candidate(String id, String hash) {
        open(); return read(candidatePath(id, hash), KbCandidateProxy.Candidate.class);
    }
    public synchronized void candidate(String id, KbCandidateProxy.Candidate candidate) {
        open(); Path path = candidatePath(id, candidate.candidateHash());
        if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            var old = read(path, KbCandidateProxy.Candidate.class);
            if (!old.equals(candidate)) { throw new ServiceException("同一候选哈希的快照发生变化", 409); }
            return;
        }
        write(path, candidate);
    }
    public static String ownerHash(String owner) { return hash(owner).substring(0, 16); }
    public static String hash(String value) { return KbReviewLedger.hash(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)); }
    private Path jobPath(String id) {
        if (id == null || !id.matches("run-[a-f0-9]{16}-[a-f0-9]{32}")) { throw new ServiceException("任务身份无效", 400); }
        return directory.resolve(id + ".job.json");
    }
    private Path candidatePath(String id, String hash) {
        jobPath(id);
        if (hash == null || !hash.matches("[a-f0-9]{64}")) { throw new ServiceException("候选哈希无效", 400); }
        return directory.resolve(id + "." + hash + ".candidate.json");
    }
    private <T> T read(Path path, Class<T> type) {
        try {
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.size(path) > 8 * 1024 * 1024) { throw unavailable(); }
            return tools.jackson.databind.json.JsonMapper.builder()
                    .enable(tools.jackson.core.StreamReadFeature.STRICT_DUPLICATE_DETECTION).build().readValue(Files.readAllBytes(path), type);
        } catch (IOException | tools.jackson.core.JacksonException error) { throw unavailable(); }
    }
    private void write(Path path, Object value) {
        Path temp = null;
        try {
            if (Files.isSymbolicLink(path)) { throw unavailable(); }
            byte[] bytes = JSON.toJSONBytes(value);
            if (bytes.length > 8 * 1024 * 1024) { throw new ServiceException("任务账册容量限制", 409); }
            temp = Files.createTempFile(directory, ".write-", ".tmp");
            try (FileChannel out = FileChannel.open(temp, StandardOpenOption.WRITE)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) { out.write(buffer); }
                out.force(true);
            }
            Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            try (FileChannel dir = FileChannel.open(directory, StandardOpenOption.READ)) { dir.force(true); }
        } catch (IOException error) { throw unavailable(); }
        finally { if (temp != null) { try { Files.deleteIfExists(temp); } catch (IOException ignored) { /* Original failure remains. */ } } }
    }
    private static ServiceException unavailable() { return new ServiceException("制作任务持久账册不可用，请恢复原目录；不得初始化空账册替代", 503); }
    @Override @PreDestroy
    public synchronized void close() {
        try { if (lock != null) { lock.release(); } if (channel != null) { channel.close(); } }
        catch (IOException error) { throw unavailable(); }
        finally { lock = null; channel = null; }
    }
}
