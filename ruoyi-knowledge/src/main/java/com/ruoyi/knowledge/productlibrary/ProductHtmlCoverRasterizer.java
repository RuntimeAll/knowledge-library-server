package com.ruoyi.knowledge.productlibrary;

import com.openhtmltopdf.extend.FSStream;
import com.openhtmltopdf.java2d.api.BufferedImagePageProcessor;
import com.openhtmltopdf.java2d.api.FSPage;
import com.openhtmltopdf.java2d.api.FSPageProcessor;
import com.openhtmltopdf.java2d.api.Java2DRendererBuilder;
import com.openhtmltopdf.outputdevice.helper.ExternalResourceControlPriority;
import com.openhtmltopdf.outputdevice.helper.ExternalResourceType;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import org.jsoup.Jsoup;
import org.jsoup.helper.W3CDom;
import org.jsoup.nodes.DataNode;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.springframework.stereotype.Component;

/** Renders one static viewport without a browser or external resource access. */
@Component
class ProductHtmlCoverRasterizer {
    private static final int MAX_SOURCE_BYTES = 1024 * 1024;
    private static final int MAX_ELEMENTS = 1500;
    private static final int MAX_DEPTH = 48;
    private static final int MAX_IMAGE_EDGE = 4096;
    private static final int SAMPLED_IMAGE_EDGE = 1024;
    private static final int MAX_IMAGES = 8;
    private static final int VIEWPORT_WIDTH = 760;
    private static final int VIEWPORT_HEIGHT = 1000;
    private static final int COVER_EDGE = 420;
    private static final String IMAGE_SCHEME = "cover-embedded";
    private static final Set<String> RASTER_FORMATS = Set.of("png", "jpeg", "gif", "webp");
    private static final Pattern EMBEDDED_RASTER = Pattern.compile(
            "data:image/(?:png|jpeg|gif|webp);base64,", Pattern.CASE_INSENSITIVE);
    private static final Pattern CSS_PAGE = Pattern.compile("@\\s*page\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern LONG_NUMBER = Pattern.compile("[0-9]{20}");
    private static final Pattern CSS_DIMENSION = Pattern.compile(
            "([+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:e[+-]?[0-9]+)?)"
                    + "(px|pt|pc|cm|mm|in|em|ex|rem|vh|vw|vmin|vmax|%)", Pattern.CASE_INSENSITIVE);

    static boolean supports(long fileSize) {
        return fileSize > 0 && fileSize <= MAX_SOURCE_BYTES;
    }

    BufferedImage render(InputStream source, long fileSize) throws IOException {
        if (!supports(fileSize)) {
            throw new IOException("HTML cover input exceeds its size limit");
        }
        byte[] content = source.readNBytes(MAX_SOURCE_BYTES + 1);
        if (content.length != fileSize) {
            throw new IOException("HTML cover input length is invalid");
        }
        Document document = Jsoup.parse(new ByteArrayInputStream(content), null, "");
        Map<String, byte[]> images = prepare(document);
        try {
            BufferedImage viewport = paint(document, images);
            if (hasPaintedContent(viewport)) {
                return viewport;
            }
        } catch (RuntimeException malformed) {
            throw new IOException("HTML cover could not be rendered", malformed);
        }
        throw new IOException("HTML has no renderable static first screen");
    }

    private static Map<String, byte[]> prepare(Document document) throws IOException {
        // Remove active content and document-level resource hooks before building the renderer DOM.
        document.select("script,iframe,frame,frameset,object,embed,applet,video,audio,link,base,meta,template,canvas")
                .remove();
        var elements = document.getAllElements();
        if (elements.size() > MAX_ELEMENTS || document.body().text().length() > 100_000) {
            throw new IOException("HTML cover exceeds its layout limit");
        }
        for (Element element : elements) {
            if (element.parents().size() > MAX_DEPTH) {
                throw new IOException("HTML cover exceeds its nesting limit");
            }
            element.attributes().asList().forEach(attribute -> {
                String key = attribute.getKey();
                if (key.startsWith("on") || key.equals("background") || key.equals("srcset")) {
                    element.removeAttr(key);
                }
            });
            if (element.normalName().equals("style")) {
                if (!safeLayoutStyle(element.data())) {
                    element.remove();
                }
            } else if (element.hasAttr("style") && !safeLayoutStyle(element.attr("style"))) {
                element.removeAttr("style");
            }
            boundSpan(element, "colspan");
            boundSpan(element, "rowspan");
        }

        // Rewrite the only allowed resource entries to private resolver keys.
        Map<String, byte[]> images = new HashMap<>();
        for (Element image : document.select("img,svg")) {
            // Nested SVG content is rendered only as part of its outer image.
            if (image.parent() == null || image.parent().closest("svg") != null) {
                continue;
            }
            boolean svg = image.normalName().equals("svg");
            byte[] data = images.size() < MAX_IMAGES
                    ? (svg ? inlineSvg(image) : embeddedRaster(image.attr("src"))) : null;
            if (data == null) {
                image.remove();
            } else {
                String uri = IMAGE_SCHEME + ":" + images.size();
                images.put(uri, data);
                if (svg) {
                    image.empty().tagName("img").removeAttr("xmlns").removeAttr("viewBox");
                }
                image.attr("src", uri);
            }
        }
        document.head().appendElement("style").appendChild(new DataNode(
                "@page { size: " + VIEWPORT_WIDTH + "px " + VIEWPORT_HEIGHT + "px; margin: 0; }"));
        return images;
    }

    private static boolean safeLayoutStyle(String css) {
        if (css.length() > 65_536 || css.indexOf('\\') >= 0) {
            return false;
        }
        String decodedComments = withoutComments(css);
        if (CSS_PAGE.matcher(decodedComments).find() || LONG_NUMBER.matcher(decodedComments).find()) {
            return false;
        }
        var numbers = CSS_DIMENSION.matcher(decodedComments);
        while (numbers.find()) {
            if (Math.abs(Double.parseDouble(numbers.group(1))) > 8192) {
                return false;
            }
        }
        return true;
    }

    private static String withoutComments(String css) {
        var result = new StringBuilder(css.length());
        int offset = 0;
        int start;
        while ((start = css.indexOf("/*", offset)) >= 0) {
            result.append(css, offset, start);
            int end = css.indexOf("*/", start + 2);
            if (end < 0) {
                return result.toString();
            }
            offset = end + 2;
        }
        return result.append(css, offset, css.length()).toString();
    }

    private static void boundSpan(Element element, String attribute) {
        if (element.hasAttr(attribute) && !element.attr(attribute).matches("[1-9][0-9]?")) {
            element.removeAttr(attribute);
        }
    }

    private static byte[] embeddedRaster(String src) {
        var prefix = EMBEDDED_RASTER.matcher(src);
        if (!prefix.lookingAt() || src.length() > MAX_SOURCE_BYTES) {
            return null;
        }
        try {
            byte[] content = Base64.getDecoder().decode(src.substring(prefix.end()));
            try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(content))) {
                var readers = ImageIO.getImageReaders(input);
                if (!readers.hasNext()) {
                    return null;
                }
                var reader = readers.next();
                try {
                    if (!RASTER_FORMATS.contains(reader.getFormatName().toLowerCase(Locale.ROOT))) {
                        return null;
                    }
                    reader.setInput(input, true, true);
                    int width = reader.getWidth(0);
                    int height = reader.getHeight(0);
                    int edge = Math.max(width, height);
                    if (width <= 0 || height <= 0 || edge > MAX_IMAGE_EDGE) {
                        return null;
                    }
                    var param = reader.getDefaultReadParam();
                    int sample = (edge - 1) / SAMPLED_IMAGE_EDGE + 1;
                    param.setSourceSubsampling(sample, sample, 0, 0);
                    return png(reader.read(0, param));
                } finally {
                    reader.dispose();
                }
            }
        } catch (IOException | RuntimeException malformed) {
            return null;
        }
    }

    private static byte[] inlineSvg(Element element) {
        if (!element.hasAttr("xmlns")) {
            element.attr("xmlns", "http://www.w3.org/2000/svg");
        }
        byte[] content = element.outerHtml().getBytes(StandardCharsets.UTF_8);
        try {
            return png(ProductCoverRasterizer.svgImage(new ByteArrayInputStream(content), content.length));
        } catch (IOException | RuntimeException malformed) {
            return null;
        }
    }

    private static byte[] png(BufferedImage image) throws IOException {
        var output = new ByteArrayOutputStream();
        return ImageIO.write(image, "png", output) ? output.toByteArray() : null;
    }

    private static BufferedImage paint(Document document, Map<String, byte[]> images) throws IOException {
        var layout = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB).createGraphics();
        var processor = new BufferedImagePageProcessor(BufferedImage.TYPE_INT_RGB, (double) COVER_EDGE / VIEWPORT_HEIGHT);
        try {
            var builder = new Java2DRendererBuilder()
                    .withW3cDocument(W3CDom.convert(document), null)
                    .useEnvironmentFonts(true)
                    .useLayoutGraphics(layout)
                    .toPageProcessor(new FSPageProcessor() {
                        @Override
                        public FSPage createPage(int page, int width, int height) {
                            return processor.createPage(page, VIEWPORT_WIDTH, VIEWPORT_HEIGHT);
                        }

                        @Override
                        public void finishPage(FSPage page) {
                            processor.finishPage(page);
                        }
                    })
                    .useUriResolver((base, uri) -> images.containsKey(uri) ? uri : null)
                    .useProtocolsStreamImplementation(uri -> imageStream(images.get(uri)), IMAGE_SCHEME)
                    .useExternalResourceAccessControl((uri, type) -> rasterAllowed(images, uri, type),
                            ExternalResourceControlPriority.RUN_BEFORE_RESOLVING_URI)
                    .useExternalResourceAccessControl((uri, type) -> rasterAllowed(images, uri, type),
                            ExternalResourceControlPriority.RUN_AFTER_RESOLVING_URI);
            builder.runFirstPage();
            return processor.getPageImages().get(0);
        } finally {
            layout.dispose();
        }
    }

    private static boolean rasterAllowed(Map<String, byte[]> images, String uri, ExternalResourceType type) {
        return ExternalResourceType.IMAGE_RASTER == type && images.containsKey(uri);
    }

    private static FSStream imageStream(byte[] bytes) {
        if (bytes == null) {
            return null;
        }
        return new FSStream() {
            @Override
            public InputStream getStream() {
                return new ByteArrayInputStream(bytes);
            }

            @Override
            public Reader getReader() {
                return null;
            }
        };
    }

    private static boolean hasPaintedContent(BufferedImage viewport) {
        for (int y = 0; y < viewport.getHeight(); y++) {
            int left = viewport.getRGB(0, y);
            for (int x = 1; x < viewport.getWidth(); x++) {
                // A fixed projection canvas can leave only solid background bands behind.
                if (viewport.getRGB(x, y) != left) {
                    return true;
                }
            }
        }
        return false;
    }
}
