package com.ruoyi.knowledge.storage;

import java.io.IOException;
import java.nio.ByteBuffer;
import org.springframework.stereotype.Component;

/** Only derived, immutable first-page PNGs enter this namespace. No public URL is issued. */
@Component
public final class ShelfImageStore {
    private final ObjectStorage storage;
    private final KbStorageProperties config;

    public ShelfImageStore(ObjectStorage storage, KbStorageProperties config) {
        this.storage = storage;
        this.config = config;
    }

    public boolean enabled() {
        return config.isEnabled() && !config.isTestMode() && "ALIYUN_OSS".equals(storage.provider())
                && config.getPrefix() != null && config.getPrefix().matches("knowledge-library(?:/[a-zA-Z0-9_-]+)*");
    }

    private String key(String fingerprint) {
        if (!enabled() || !fingerprint.matches("[a-f0-9]{64}")) { throw new IllegalArgumentException(); }
        return config.getPrefix() + "/shelf-first-page/v1/" + fingerprint + ".png";
    }

    public byte[] read(String fingerprint, boolean thumb) throws IOException {
        try (var input = storage.shelfImage(config.getBucket(), key(fingerprint), thumb)) {
            if (input == null) { return null; }
            byte[] png = input.readNBytes((thumb ? 2 : 8) * 1024 * 1024 + 1);
            validate(png, thumb);
            return png;
        }
    }

    public void save(String fingerprint, byte[] png) throws IOException {
        validate(png, false);
        storage.put(config.getBucket(), key(fingerprint), png, "image/png");
    }

    private static void validate(byte[] png, boolean thumb) throws IOException {
        int edge = thumb ? 640 : 1260;
        var buffer = ByteBuffer.wrap(png);
        if (png.length < 33 || png.length > (thumb ? 2 : 8) * 1024 * 1024
                || buffer.getLong(0) != 0x89504e470d0a1a0aL || buffer.getInt(12) != 0x49484452
                || buffer.getInt(16) <= 0 || buffer.getInt(16) > edge
                || buffer.getInt(20) <= 0 || buffer.getInt(20) > edge) {
            throw new IOException("Invalid shelf image");
        }
    }
}
