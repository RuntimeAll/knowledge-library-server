package com.ruoyi.knowledge.productlibrary;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.zip.CRC32;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

@Component
class ProductCoverFiles {
    private static final String SCHEMA = "kb-shelf-cover/v1";
    private static final String RENDERER = "browser-first-page-v1";
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    private static final int MAX_RECEIPT_BYTES = 4096;
    private static final int MAX_PNG_BYTES = 512 * 1024;
    private static final int MAX_EDGE = 420;
    private static final long PNG_SIGNATURE = 0x89504e470d0a1a0aL;
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();
    private final Path directory;

    ProductCoverFiles(@Value("${knowledge.product-library.cover-directory:}") String configured) {
        directory = configured.isBlank() ? null : Path.of(configured).toAbsolutePath().normalize();
    }

    byte[] read(String workId, String versionId, String sourceSha256) {
        if (directory == null || workId == null || versionId == null || sourceSha256 == null
                || !IDENTIFIER.matcher(workId).matches() || !IDENTIFIER.matcher(versionId).matches()) {
            return null;
        }
        String source = sourceSha256.toLowerCase(Locale.ROOT);
        if (!SHA256.matcher(source).matches()) {
            return null;
        }
        Path version = directory.resolve(RENDERER).resolve(workId).resolve(versionId);
        try {
            var receipt = JSON.readTree(readFile(version.resolve(source + ".json"), MAX_RECEIPT_BYTES));
            String pngSha = receipt.path("pngSha256").asString("");
            if (!SCHEMA.equals(receipt.path("schemaVersion").asString())
                    || !RENDERER.equals(receipt.path("renderer").asString())
                    || !workId.equals(receipt.path("workId").asString())
                    || !versionId.equals(receipt.path("versionId").asString())
                    || !source.equals(receipt.path("sourceSha256").asString())
                    || !SHA256.matcher(pngSha).matches()) {
                return null;
            }
            byte[] png = readFile(version.resolve(source + ".png"), MAX_PNG_BYTES);
            return pngSha.equals(sha256(png)) ? sanitizedPng(png) : null;
        } catch (IOException | RuntimeException invalid) {
            return null;
        }
    }

    private static byte[] readFile(Path file, int limit) throws IOException {
        for (Path ancestor = file.getParent(); ancestor != null; ancestor = ancestor.getParent()) {
            if (!Files.isDirectory(ancestor, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Cover directory unavailable");
            }
        }
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > limit) {
            throw new IOException("Cover file unavailable");
        }
        try (var input = Files.newInputStream(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = input.readNBytes(limit + 1);
            if (bytes.length == 0 || bytes.length > limit) {
                throw new IOException("Cover file size out of range");
            }
            return bytes;
        }
    }

    private static byte[] sanitizedPng(byte[] png) throws IOException {
        ByteBuffer bytes = ByteBuffer.wrap(png);
        if (bytes.getLong() != PNG_SIGNATURE) {
            return null;
        }
        var clean = new ByteArrayOutputStream(png.length);
        clean.write(png, 0, Long.BYTES);
        int width = 0;
        int height = 0;
        boolean imageData = false;
        boolean ended = false;
        while (bytes.remaining() >= 12) {
            int start = bytes.position();
            int length = bytes.getInt();
            String type = new String(png, start + 4, 4, StandardCharsets.US_ASCII);
            int data = start + 8;
            if (length < 0 || length > bytes.remaining() - 8 || !validCrc(png, start, length)) {
                return null;
            }
            int end = data + length + 4;
            if (start == 8) {
                if (!"IHDR".equals(type) || length != 13) {
                    return null;
                }
                width = bytes.getInt(data);
                height = bytes.getInt(data + 4);
                if (width < 1 || height < 1 || width > MAX_EDGE || height > MAX_EDGE) {
                    return null;
                }
            } else if ("IHDR".equals(type) || "acTL".equals(type) || "fcTL".equals(type) || "fdAT".equals(type)) {
                return null;
            }
            switch (type) {
                case "IHDR" -> clean.write(png, start, end - start);
                case "PLTE", "tRNS" -> {
                    if (imageData || length > ("PLTE".equals(type) ? 768 : 256)) {
                        return null;
                    }
                    clean.write(png, start, end - start);
                }
                case "IDAT" -> {
                    imageData = true;
                    clean.write(png, start, end - start);
                }
                case "IEND" -> {
                    if (!imageData || length != 0 || end != png.length) {
                        return null;
                    }
                    clean.write(png, start, end - start);
                    ended = true;
                }
                default -> {
                    if (type.charAt(0) < 'a' || type.charAt(0) > 'z') {
                        return null;
                    }
                }
            }
            bytes.position(end);
        }
        if (!ended) {
            return null;
        }
        byte[] sanitized = clean.toByteArray();
        var readers = ImageIO.getImageReadersByFormatName("png");
        if (!readers.hasNext()) {
            return null;
        }
        var reader = readers.next();
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(sanitized))) {
            reader.setInput(input, true, true);
            var image = reader.read(0);
            return image != null && image.getWidth() == width && image.getHeight() == height ? sanitized : null;
        } finally {
            reader.dispose();
        }
    }

    private static boolean validCrc(byte[] png, int start, int length) {
        var crc = new CRC32();
        crc.update(png, start + 4, length + 4);
        return (int) crc.getValue() == ByteBuffer.wrap(png).getInt(start + 8 + length);
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 unavailable", unavailable);
        }
    }
}
