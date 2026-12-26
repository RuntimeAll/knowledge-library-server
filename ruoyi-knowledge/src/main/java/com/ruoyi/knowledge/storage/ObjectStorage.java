package com.ruoyi.knowledge.storage;

import java.io.InputStream;

/** Infrastructure boundary; business services never depend on an OSS SDK. */
public interface ObjectStorage {
    default String provider() { return "ALIYUN_OSS"; }
    record PutResult(String versionId) { }
    record StoredObject(String versionId, long contentLength, String sha256) { }
    StoredObject stat(String bucket, String objectKey);
    PutResult put(String bucket, String objectKey, byte[] bytes, String contentType);
    InputStream open(String bucket, String objectKey, String versionId);
    String previewUrl(String bucket, String objectKey, String versionId, int validSeconds);
    /** Fixed image transformation for display; never replaces the stored original. */
    String imagePreviewUrl(String bucket, String objectKey, String versionId, int validSeconds);
    /** Null means that a derived image is not cached or this provider is offline. */
    default InputStream shelfImage(String bucket, String key, boolean thumb) { return null; }
    void delete(String bucket, String objectKey, String versionId);
}
