package com.ruoyi.knowledge.productlibrary;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

class ProductHtmlCoverRasterizerTest {
    private final ProductHtmlCoverRasterizer renderer = new ProductHtmlCoverRasterizer();

    @Test
    void clipsStaticLayoutToFirstScreenAndRendersItsInlineRaster() throws IOException {
        var asset = new BufferedImage(48, 48, BufferedImage.TYPE_INT_RGB);
        var graphics = asset.createGraphics();
        graphics.setColor(Color.RED);
        graphics.fillRect(0, 0, asset.getWidth(), asset.getHeight());
        graphics.dispose();
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(asset, "png", bytes);
        String image = Base64.getEncoder().encodeToString(bytes.toByteArray());

        BufferedImage cover = render("""
                <html><head><style>
                .heading { background-color:#1648b3; width:520px; height:54px; color:white; }
                .second { margin-top:1150px; height:120px; width:400px; background-color:#ff00ff; }
                </style></head><body>
                <h1 class="heading">科学实验与观察</h1>
                <img width="48" height="48" src="data:image/png;base64,%s">
                <div class="second">Second screen only</div>
                </body></html>
                """.formatted(image));

        assertTrue(cover.getWidth() <= 420 && cover.getHeight() <= 420);
        assertTrue(hasColor(cover, 0x1648b3));
        assertTrue(hasColor(cover, 0xff0000));
        assertEquals(false, hasColor(cover, 0xff00ff));
    }

    @Test
    void staticInlineSvgBecomesPixels() throws IOException {
        BufferedImage cover = render("""
                <html><body>
                  <svg xmlns="http://www.w3.org/2000/svg" width="90" height="70" viewBox="0 0 90 70">
                    <rect x="0" y="0" width="90" height="70" fill="#168344" />
                  </svg>
                </body></html>
                """);
        assertTrue(hasColor(cover, 0x168344));
    }

    @Test
    void externalStylesImagesAndScriptsCannotFetch() throws IOException {
        AtomicInteger requests = new AtomicInteger();
        HttpServer probe = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        probe.createContext("/", exchange -> {
            requests.incrementAndGet();
            exchange.sendResponseHeaders(404, -1);
            exchange.close();
        });
        probe.start();
        try {
            String origin = "http://127.0.0.1:" + probe.getAddress().getPort();
            BufferedImage cover = render("""
                    <html><head>
                      <base href="%s/">
                      <link rel="stylesheet" href="%s/linked.css">
                      <style>@import url('%s/import.css');
                      .badge { width:100px; height:100px; background-color:#124f50;
                      background-image:url('%s/background.png'); }</style>
                    </head><body>
                      <div class="badge">Static title</div>
                      <img src="%s/pixel.png">
                      <script>fetch('%s/script')</script>
                      <iframe src="%s/frame"></iframe>
                      <object data="%s/object"></object>
                    </body></html>
                    """.formatted(origin, origin, origin, origin, origin, origin, origin, origin));

            assertTrue(hasColor(cover, 0x124f50));
            assertEquals(0, requests.get());
        } finally {
            probe.stop(0);
        }
    }

    @Test
    void scriptOnlyMarkupAndMismatchedSourceLengthHaveNoCover() {
        assertThrows(IOException.class, () -> render("<script>document.write('screen')</script>"));
        assertThrows(IOException.class, () -> renderer.render(new ByteArrayInputStream(new byte[] {13}), 2));
    }

    @Test
    void emptyProjectionBackgroundHasNoCover() {
        assertThrows(IOException.class, () -> render("""
                <html><body style="margin:0;background:#132335">
                  <div style="height:500px;margin:0;background:#f8f1e3"></div>
                  <canvas id="projection"></canvas>
                  <script>document.write('canvas content requires JavaScript')</script>
                </body></html>
                """));
    }

    private BufferedImage render(String html) throws IOException {
        byte[] bytes = html.getBytes(StandardCharsets.UTF_8);
        return renderer.render(new ByteArrayInputStream(bytes), bytes.length);
    }

    private static boolean hasColor(BufferedImage image, int rgb) {
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                if ((image.getRGB(x, y) & 0xffffff) == rgb) {
                    return true;
                }
            }
        }
        return false;
    }
}
