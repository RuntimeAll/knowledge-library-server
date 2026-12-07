package com.ruoyi.knowledge.productlibrary;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.jcodec.api.awt.AWTSequenceEncoder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProductMp4CoverRasterizerTest {
    @TempDir Path folder;

    @Test
    void usesTheFirstDisplayFrameAndNotTheSecond() throws IOException {
        var cover = ProductMp4CoverRasterizer.firstFrame(makeClip());
        assertEquals(64, cover.getWidth());
        assertEquals(32, cover.getHeight());
        assertRed(cover.getRGB(16, 16));
        assertGreen(cover.getRGB(48, 16));
    }

    @Test
    void appliesTheContainerDisplayRotation() throws IOException {
        Path movie = makeClip();
        byte[] bytes = Files.readAllBytes(movie);
        int matrix = atomTag(bytes, "tkhd") + 44;
        ByteBuffer data = ByteBuffer.wrap(bytes);
        int[] clockwise = { 0, 65536, 0, -65536, 0, 0, 0, 0, 1073741824 };
        for (int i = 0; i < clockwise.length; i++) {
            data.putInt(matrix + i * 4, clockwise[i]);
        }
        Files.write(movie, bytes);
        var cover = ProductMp4CoverRasterizer.firstFrame(movie);
        assertEquals(32, cover.getWidth());
        assertEquals(64, cover.getHeight());
        assertRed(cover.getRGB(16, 16));
        assertGreen(cover.getRGB(16, 48));
    }

    @Test
    void rejectsMalformedFileAndUnboundedSampleTable() throws IOException {
        var invalid = folder.resolve("invalid.mp4");
        Files.writeString(invalid, "not an mp4");
        assertThrows(IOException.class, () -> ProductMp4CoverRasterizer.firstFrame(invalid));
        Path movie = makeClip();
        byte[] bytes = Files.readAllBytes(movie);
        int count = atomTag(bytes, "stsz") + 12;
        ByteBuffer.wrap(bytes).putInt(count, Integer.MAX_VALUE);
        Files.write(movie, bytes);
        assertThrows(IOException.class, () -> ProductMp4CoverRasterizer.firstFrame(movie));
    }

    private Path makeClip() throws IOException {
        Path file = folder.resolve("example.mp4");
        var encoder = AWTSequenceEncoder.createSequenceEncoder(file.toFile(), 25);
        encoder.encodeImage(frame(Color.RED, Color.GREEN));
        encoder.encodeImage(frame(Color.BLUE, Color.BLUE));
        encoder.finish();
        return file;
    }

    private static BufferedImage frame(Color left, Color right) {
        var image = new BufferedImage(64, 32, BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        try {
            graphics.setColor(left);
            graphics.fillRect(0, 0, 32, 32);
            graphics.setColor(right);
            graphics.fillRect(32, 0, 32, 32);
            return image;
        } finally {
            graphics.dispose();
        }
    }

    private static void assertRed(int rgb) {
        var color = new Color(rgb);
        assertTrue(color.getRed() > 190 && color.getGreen() < 90 && color.getBlue() < 90);
    }

    private static void assertGreen(int rgb) {
        var color = new Color(rgb);
        assertTrue(color.getGreen() > 190 && color.getRed() < 90 && color.getBlue() < 90);
    }

    private static int atomTag(byte[] bytes, String name) {
        byte[] tag = name.getBytes(StandardCharsets.ISO_8859_1);
        for (int i = 0; i <= bytes.length - 4; i++) {
            if (bytes[i] == tag[0] && bytes[i + 1] == tag[1] && bytes[i + 2] == tag[2] && bytes[i + 3] == tag[3]) {
                return i;
            }
        }
        throw new AssertionError("Fixture has no " + name + " atom");
    }
}
