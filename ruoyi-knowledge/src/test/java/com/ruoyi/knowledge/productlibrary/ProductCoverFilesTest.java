package com.ruoyi.knowledge.productlibrary;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.zip.CRC32;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class ProductCoverFilesTest {
    private static final String HASH = "d".repeat(64);
    @TempDir Path temporary;

    @Test
    void validatesTheVersionAndStripsAncillaryDataFromThePng() throws Exception {
        Path root = temporary.toRealPath();
        byte[] raw = withTextChunk(png(27));
        write(root, raw, "work", HASH, hash(raw));
        var files = new ProductCoverFiles(root.toString());
        byte[] result = files.read("work", "v1", HASH);
        assertNotNull(result);
        assertFalse(new String(result, StandardCharsets.ISO_8859_1).contains("private content"));
        assertEquals(Color.MAGENTA.getRGB(), ImageIO.read(new ByteArrayInputStream(result)).getRGB(0, 0));
        assertNull(files.read("work", "v2", HASH));
        assertNull(files.read("work", "v1", "a".repeat(64)));
    }

    @Test
    void rejectsWrongMetadataCorruptImagesAndOversizedFiles() throws Exception {
        Path root = temporary.toRealPath();
        var files = new ProductCoverFiles(root.toString());
        byte[] valid = png(31);
        write(root, valid, "wrong", HASH, hash(valid));
        assertNull(files.read("work", "v1", HASH));
        write(root, valid, "work", HASH, "0".repeat(64));
        assertNull(files.read("work", "v1", HASH));
        byte[] invalid = Arrays.copyOf(valid, valid.length + 1);
        write(root, invalid, "work", HASH, hash(invalid));
        assertNull(files.read("work", "v1", HASH));
        byte[] wide = png(421);
        write(root, wide, "work", HASH, hash(wide));
        assertNull(files.read("work", "v1", HASH));
        byte[] large = new byte[512 * 1024 + 1];
        write(root, large, "work", HASH, hash(large));
        assertNull(files.read("work", "v1", HASH));
    }

    @Test
    void rejectsBothAncestorAndFinalFileSymlinks() throws Exception {
        Path root = temporary.toRealPath();
        byte[] valid = png(32);
        Path data = write(root, valid, "work", HASH, hash(valid));
        var files = new ProductCoverFiles(root.toString());
        Path other = Files.createDirectory(root.resolve("other-version"));
        Path original = other.resolve("original.png");
        Files.move(data, original);
        Files.createSymbolicLink(data, original);
        assertNull(files.read("work", "v1", HASH));
        Files.delete(data);
        Files.move(original, data);
        Path version = data.getParent();
        Files.move(version, root.resolve("moved-version"));
        Files.createSymbolicLink(version, root.resolve("moved-version"));
        assertNull(files.read("work", "v1", HASH));
    }

    private static Path write(Path root, byte[] png, String work, String source, String hash) throws IOException {
        Path dir = Files.createDirectories(root.resolve("browser-first-page-v1/work/v1"));
        Files.writeString(dir.resolve(HASH + ".json"), """
                {"schemaVersion":"kb-shelf-cover/v1","renderer":"browser-first-page-v1",
                 "workId":"%s","versionId":"v1","sourceSha256":"%s","pngSha256":"%s"}
                """.formatted(work, source, hash));
        return Files.write(dir.resolve(HASH + ".png"), png);
    }

    private static byte[] png(int width) throws IOException {
        var image = new BufferedImage(width, 20, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, Color.MAGENTA.getRGB());
        var output = new ByteArrayOutputStream();
        ImageIO.write(image, "png", output);
        return output.toByteArray();
    }

    private static byte[] withTextChunk(byte[] png) {
        byte[] typeAndText = "tEXtcomment\u0000private content".getBytes(StandardCharsets.ISO_8859_1);
        var crc = new CRC32();
        crc.update(typeAndText);
        return ByteBuffer.allocate(png.length + typeAndText.length + 8)
                .put(png, 0, 33)
                .putInt(typeAndText.length - 4)
                .put(typeAndText)
                .putInt((int) crc.getValue())
                .put(png, 33, png.length - 33)
                .array();
    }

    private static String hash(byte[] png) throws NoSuchAlgorithmException {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(png));
    }
}
