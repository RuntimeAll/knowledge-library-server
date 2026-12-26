package com.ruoyi.knowledge.productlibrary;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import javax.imageio.ImageIO;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.junit.jupiter.api.Test;

class ProductCoverRasterizerTest {
    private final ProductCoverRasterizer rasterizer = new ProductCoverRasterizer(mock(ProductHtmlCoverRasterizer.class));

    @Test
    void enlargedPreviewAndOfflineThumbnailOnlyUseTheFirstPage() throws IOException {
        byte[] pdf = twoPagePdf(false);
        byte[] page = rasterizer.firstPage(new ByteArrayInputStream(pdf), "application/pdf", pdf.length);
        BufferedImage hd = ImageIO.read(new ByteArrayInputStream(page));
        assertEquals(1260, hd.getHeight(), 1);
        assertEquals(Color.RED.getRGB(), hd.getRGB(315, 630));
        byte[] reduced = ProductCoverRasterizer.localThumbnail(page);
        BufferedImage thumb = ImageIO.read(new ByteArrayInputStream(reduced));
        assertEquals(640, thumb.getHeight());
        assertEquals(Color.RED.getRGB(), thumb.getRGB(160, 320));
    }

    @Test
    void rasterizesOnlyTheFirstPdfPage() throws IOException {
        BufferedImage cover = render(twoPagePdf(false), "application/pdf");
        assertEquals(210, cover.getWidth());
        assertEquals(420, cover.getHeight());
        assertEquals(Color.RED.getRGB(), cover.getRGB(105, 210));
    }

    @Test
    void reducesTransparentImageAndFillsWhite() throws IOException {
        BufferedImage original = new BufferedImage(840, 500, BufferedImage.TYPE_INT_ARGB);
        var graphics = original.createGraphics();
        try {
            graphics.setColor(Color.BLUE);
            graphics.fillRect(300, 100, 200, 200);
        } finally {
            graphics.dispose();
        }
        var png = new ByteArrayOutputStream();
        ImageIO.write(original, "png", png);

        BufferedImage cover = render(png.toByteArray(), "image/png");
        assertEquals(420, cover.getWidth());
        assertEquals(250, cover.getHeight());
        assertEquals(Color.WHITE.getRGB(), cover.getRGB(0, 0));
        assertEquals(Color.BLUE.getRGB(), cover.getRGB(200, 100));
    }

    @Test
    void rasterizesRealWebpBytesWithLegacyMimeParameters() throws IOException {
        byte[] webp = Base64.getDecoder().decode("UklGRhwAAABXRUJQVlA4TA8AAAAvA0AAAAfQ/4j+ByKi/wEA");
        BufferedImage cover = render(webp, " Image/WebP; version=1 ");
        assertEquals(4, cover.getWidth());
        assertEquals(2, cover.getHeight());
        assertEquals(Color.GREEN.getRGB(), cover.getRGB(2, 1));
    }

    @Test
    void rasterizesStaticSvgWithLocalPaintAndIgnoresActiveContent() throws IOException {
        byte[] svg = """
            <svg xmlns="http://www.w3.org/2000/svg" width="800" height="400">
              <defs>
                <linearGradient id="red">
                  <stop offset="0" stop-color="red"/><stop offset="1" stop-color="red"/>
                </linearGradient>
              </defs>
              <rect x="80" y="80" width="320" height="160" fill="url(#red)"/>
              <script>document.documentElement.innerHTML = '';</script>
              <foreignObject x="0" y="0" width="800" height="400"/>
            </svg>
            """.getBytes(StandardCharsets.UTF_8);
        BufferedImage cover = render(svg, "image/svg+xml; charset=UTF-8");
        assertEquals(420, cover.getWidth());
        assertEquals(210, cover.getHeight());
        assertEquals(Color.RED.getRGB(), cover.getRGB(80, 80));
        assertEquals(Color.WHITE.getRGB(), cover.getRGB(0, 0));
    }

    @Test
    void rejectsSvgWithDoctype() {
        byte[] svg = """
            <!DOCTYPE svg []>
            <svg xmlns="http://www.w3.org/2000/svg" width="80" height="40"/>
            """.getBytes(StandardCharsets.UTF_8);
        assertThrows(IOException.class, () -> render(svg, "image/svg+xml"));
    }

    @Test
    void treatsInvisibleSanitizedSvgAsMissingButPreservesWhiteShapes() throws IOException {
        String svg = "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"80\" height=\"40\">%s</svg>";
        byte[] activeOnly = svg.formatted("<script>draw();</script>")
                .getBytes(StandardCharsets.UTF_8);
        assertThrows(IOException.class, () -> render(activeOnly, "image/svg+xml"));
        byte[] white = svg.formatted("<rect width=\"80\" height=\"40\" fill=\"white\"/>")
                .getBytes(StandardCharsets.UTF_8);
        assertEquals(Color.WHITE.getRGB(), render(white, "image/svg+xml").getRGB(20, 20));
    }

    @Test
    void rejectsEncryptedCorruptAndOversizedSources() throws IOException {
        assertThrows(IOException.class, () -> render(twoPagePdf(true), "application/pdf"));
        assertThrows(IOException.class, () -> render(new byte[]{1, 2, 3}, "application/pdf"));
        assertThrows(IOException.class, () -> rasterizer.render(
                new ByteArrayInputStream(new byte[]{1, 2, 3}), "image/png", 2));
        assertFalse(ProductCoverRasterizer.supports("application/octet-stream", 1024));
        assertFalse(ProductCoverRasterizer.supports("image/svg+xml", 1024L * 1024 + 1));
        assertFalse(ProductCoverRasterizer.supports("application/pdf", 128L * 1024 * 1024 + 1));
    }

    private BufferedImage render(byte[] bytes, String contentType) throws IOException {
        byte[] png = rasterizer.render(new ByteArrayInputStream(bytes), contentType, bytes.length);
        return ImageIO.read(new ByteArrayInputStream(png));
    }

    private static byte[] twoPagePdf(boolean encrypt) throws IOException {
        try (var document = new PDDocument(); var output = new ByteArrayOutputStream()) {
            addPage(document, Color.RED);
            addPage(document, Color.BLUE);
            if (encrypt) {
                document.protect(new StandardProtectionPolicy("owner-password", "", new AccessPermission()));
            }
            document.save(output);
            return output.toByteArray();
        }
    }

    private static void addPage(PDDocument document, Color color) throws IOException {
        var page = new PDPage(new PDRectangle(300, 600));
        document.addPage(page);
        try (var stream = new PDPageContentStream(document, page)) {
            stream.setNonStrokingColor(color);
            stream.addRect(0, 0, 300, 600);
            stream.fill();
        }
    }
}
