package com.ruoyi.knowledge.storage;

import com.ruoyi.common.exception.ServiceException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.HexFormat;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** Explicit isolated-test adapter. Never instantiates an OSS client, never serves arbitrary paths. */
@Component
@Profile("task-center-local")
public class LocalObjectStorage implements ObjectStorage {
    private final Path root;
    private final String bucket;
    public LocalObjectStorage(@Value("${knowledge.task-center.local-root}") String path, KbStorageProperties properties) {
        this.root = Path.of(path).toAbsolutePath().normalize(); this.bucket = properties.getBucket();
        if (root.getParent() == null || bucket == null || bucket.isBlank()) { throw new IllegalArgumentException("本地文件根或桶配置无效"); }
        try { Files.createDirectories(root); if (!root.toRealPath().equals(root)) { throw new IllegalArgumentException("本地文件根不能含符号链接"); } }
        catch (IOException ex) { throw new IllegalStateException("本地文件根不可用", ex); }
    }
    @Override public String provider() { return "LOCAL_FS"; }
    @Override public StoredObject stat(String bucket, String key) {
        Path path = path(bucket, key); if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) { return null; }
        try { byte[] bytes = Files.readAllBytes(path); return new StoredObject(hash(bytes), bytes.length, hash(bytes)); }
        catch (IOException ex) { throw new ServiceException("本地文件读取失败"); }
    }
    @Override public PutResult put(String bucket, String key, byte[] bytes, String contentType) {
        Path path = path(bucket, key);
        try {
            Files.createDirectories(path.getParent()); path(bucket, key);
            try { Files.write(path, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE); }
            catch (java.nio.file.FileAlreadyExistsException ex) {
                if (!hash(bytes).equals(hash(Files.readAllBytes(path)))) { throw new ServiceException("本地对象已存在且字节不同，拒绝覆盖", 409); }
            }
            return new PutResult(hash(bytes));
        } catch (IOException ex) { throw new ServiceException("本地文件写入失败"); }
    }
    @Override public InputStream open(String bucket, String key, String version) {
        var stored = stat(bucket, key); if (stored == null || !stored.versionId().equals(version)) { throw new ServiceException("本地文件版本不匹配", 409); }
        try { return Files.newInputStream(path(bucket, key)); } catch (IOException ex) { throw new ServiceException("本地文件读取失败"); }
    }
    @Override public String previewUrl(String bucket, String key, String version, int seconds) { throw new ServiceException("隔离本地文件请使用有归属校验的任务文件接口", 400); }
    @Override public String imagePreviewUrl(String bucket, String key, String version, int seconds) { return previewUrl(bucket, key, version, seconds); }
    @Override public void delete(String bucket, String key, String version) {
        var stored = stat(bucket, key); if (stored == null) { return; }
        if (!stored.versionId().equals(version)) { throw new ServiceException("本地文件版本不匹配", 409); }
        try { Files.delete(path(bucket, key)); } catch (IOException ex) { throw new ServiceException("本地文件删除失败"); }
    }
    private Path path(String requestedBucket, String key) {
        if (!bucket.equals(requestedBucket) || key == null || key.isBlank() || key.startsWith("/") || key.contains("\\")) { throw new ServiceException("本地对象位置无效", 400); }
        Path candidate = root.resolve(key).normalize();
        if (!candidate.startsWith(root) || candidate.equals(root)) { throw new ServiceException("本地对象越界", 400); }
        for (Path item = candidate; item != null && item.startsWith(root); item = item.getParent()) {
            if (Files.isSymbolicLink(item)) { throw new ServiceException("本地对象不能含符号链接", 400); }
        }
        return candidate;
    }
    private String hash(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (java.security.NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }
}
