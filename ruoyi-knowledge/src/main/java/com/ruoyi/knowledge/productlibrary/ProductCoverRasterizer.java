package com.ruoyi.knowledge.productlibrary;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.FileImageInputStream;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.apache.batik.bridge.ExternalResourceSecurity;
import org.apache.batik.bridge.NoLoadExternalResourceSecurity;
import org.apache.batik.bridge.UserAgent;
import org.apache.batik.transcoder.TranscoderException;
import org.apache.batik.transcoder.TranscoderInput;
import org.apache.batik.transcoder.TranscoderOutput;
import org.apache.batik.transcoder.image.ImageTranscoder;
import org.apache.batik.util.ParsedURL;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.io.MemoryUsageSetting;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.springframework.stereotype.Component;
import org.w3c.dom.Attr;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;
import org.xml.sax.helpers.DefaultHandler;

/** Derives a single raster cover from the already selected bookshelf source. */
@Component
class ProductCoverRasterizer {
    private static final String PDF = "application/pdf";
    private static final String SVG = "image/svg+xml";
    private static final String MP4 = "video/mp4";
    private static final String SVG_NS = "http://www.w3.org/2000/svg";
    private static final Set<String> SUPPORTED_RASTER_TYPES = Set.of("image/png", "image/jpeg", "image/gif", "image/webp");
    private static final Set<String> STATIC_SVG_ELEMENTS = Set.of(
            "svg", "g", "defs", "symbol", "use", "path", "rect", "circle", "ellipse", "line", "polyline", "polygon",
            "text", "tspan", "textPath", "linearGradient", "radialGradient", "stop", "clipPath", "title", "desc");
    private static final int COVER_EDGE = 420;
    private static final int PDF_RENDER_EDGE = 3 * COVER_EDGE;
    private static final long MAX_SOURCE_BYTES = 128L * 1024 * 1024;
    private static final long MAX_SVG_BYTES = 1024 * 1024;
    private static final int MAX_SVG_ELEMENTS = 12_000;
    private static final int MAX_SVG_DEPTH = 64;
    private static final int MAX_IMAGE_EDGE = 32_768;
    private static final long MAX_IMAGE_PIXELS = 64_000_000L;
    private final ProductHtmlCoverRasterizer html;

    ProductCoverRasterizer(ProductHtmlCoverRasterizer html) {
        this.html = html;
    }

    static boolean supports(String contentType, long fileSize) {
        if (fileSize <= 0 || fileSize > MAX_SOURCE_BYTES) {
            return false;
        }
        String mime = mimeType(contentType);
        return switch (mime) {
            case SVG -> fileSize <= MAX_SVG_BYTES;
            case "text/html", "application/xhtml+xml" -> ProductHtmlCoverRasterizer.supports(fileSize);
            case PDF, MP4 -> true;
            default -> SUPPORTED_RASTER_TYPES.contains(mime);
        };
    }

    static String mimeType(String contentType) {
        if (contentType == null) {
            return "";
        }
        int separator = contentType.indexOf(';');
        String mime = separator >= 0 ? contentType.substring(0, separator) : contentType;
        return mime.strip().toLowerCase(Locale.ROOT);
    }

    byte[] render(InputStream source, String contentType, long fileSize) throws IOException {
        return render(source, contentType, fileSize, COVER_EDGE);
    }

    byte[] firstPage(InputStream source, String contentType, long fileSize) throws IOException {
        return render(source, contentType, fileSize, PDF_RENDER_EDGE);
    }

    private byte[] render(InputStream source, String contentType, long fileSize, int edge) throws IOException {
        if (!supports(contentType, fileSize)) {
            throw new IOException("Unsupported cover source");
        }
        try {
            String mime = mimeType(contentType);
            BufferedImage firstPage = switch (mime) {
                case "text/html", "application/xhtml+xml" -> html.render(source, fileSize);
                case SVG -> svgImage(source, fileSize);
                default -> storedImage(source, mime, fileSize, edge);
            };
            BufferedImage cover = PDF.equals(mime) && edge == COVER_EDGE ? downsamplePdf(firstPage) : fit(firstPage, edge);
            try (var png = new ByteArrayOutputStream()) {
                if (!ImageIO.write(cover, "png", png)) {
                    throw new IOException("Cover image encoding unavailable");
                }
                return png.toByteArray();
            }
        } catch (RuntimeException e) {
            throw new IOException("Cover source could not be rendered", e);
        }
    }

    private static BufferedImage storedImage(InputStream source, String contentType, long fileSize, int edge) throws IOException {
        Path input = Files.createTempFile("kb-product-cover-", ".bin");
        try {
            copyExactly(source, input, fileSize);
            return switch (contentType) {
                case PDF -> pdfPage(input);
                case MP4 -> ProductMp4CoverRasterizer.firstFrame(input);
                default -> imageFrame(input, contentType, edge);
            };
        } finally {
            Files.deleteIfExists(input);
        }
    }

    static BufferedImage svgImage(InputStream source, long fileSize) throws IOException {
        if (fileSize <= 0 || fileSize > MAX_SVG_BYTES) {
            throw new IOException("Cover SVG exceeds source size limit");
        }
        byte[] encoded = source.readNBytes(Math.toIntExact(fileSize + 1));
        if (encoded.length != fileSize) {
            throw new IOException("Cover SVG source length mismatch");
        }
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newDefaultInstance();
            factory.setNamespaceAware(true);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            factory.setAttribute("jdk.xml.maxElementDepth", String.valueOf(MAX_SVG_DEPTH));
            var parser = factory.newDocumentBuilder();
            parser.setErrorHandler(new DefaultHandler() {
                @Override
                public void error(SAXParseException e) throws SAXException {
                    throw e;
                }
            });
            var document = parser.parse(new ByteArrayInputStream(encoded));
            Element root = document.getDocumentElement();
            if (!SVG_NS.equals(root.getNamespaceURI()) || !"svg".equals(root.getLocalName())
                    || root.getElementsByTagName("*").getLength() >= MAX_SVG_ELEMENTS) {
                throw new IOException("Invalid or oversized cover SVG");
            }
            sanitizeSvg(document, 0);
            StaticSvgTranscoder transcoder = new StaticSvgTranscoder();
            var input = new TranscoderInput(document);
            input.setURI("memory:/kb-cover.svg");
            transcoder.transcode(input, new TranscoderOutput());
            BufferedImage result = transcoder.result;
            if (result == null || !hasVisiblePixels(result)) {
                throw new IOException("Cover SVG has no visible static content");
            }
            return result;
        } catch (ParserConfigurationException | SAXException | TranscoderException e) {
            throw new IOException("Cover SVG could not be rendered", e);
        }
    }

    private static boolean hasVisiblePixels(BufferedImage image) {
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                if (image.getRGB(x, y) >>> 24 != 0) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void sanitizeSvg(Node parent, int depth) throws IOException {
        if (depth > MAX_SVG_DEPTH) {
            throw new IOException("Cover SVG nesting exceeds limit");
        }
        for (Node child = parent.getFirstChild(); child != null; ) {
            Node next = child.getNextSibling();
            if (child instanceof Element element) {
                if (!SVG_NS.equals(element.getNamespaceURI()) || !STATIC_SVG_ELEMENTS.contains(element.getLocalName())) {
                    parent.removeChild(child);
                } else {
                    stripActiveAttributes(element);
                    sanitizeSvg(element, depth + 1);
                }
            } else if (child.getNodeType() == Node.PROCESSING_INSTRUCTION_NODE) {
                parent.removeChild(child);
            }
            child = next;
        }
    }

    private static void stripActiveAttributes(Element element) {
        var attributes = element.getAttributes();
        for (int index = attributes.getLength() - 1; index >= 0; index--) {
            Attr attribute = (Attr) attributes.item(index);
            String name = attribute.getName().toLowerCase(Locale.ROOT);
            if (name.startsWith("on") || "xml:base".equals(name)
                    || ("href".equals(attribute.getLocalName()) && !attribute.getValue().strip().startsWith("#"))) {
                element.removeAttributeNode(attribute);
            }
        }
    }

    private static final class StaticSvgTranscoder extends ImageTranscoder {
        private BufferedImage result;

        private StaticSvgTranscoder() {
            addTranscodingHint(KEY_MAX_WIDTH, (float) COVER_EDGE);
            addTranscodingHint(KEY_MAX_HEIGHT, (float) COVER_EDGE);
            addTranscodingHint(KEY_EXECUTE_ONLOAD, Boolean.FALSE);
            addTranscodingHint(KEY_ALLOWED_SCRIPT_TYPES, "");
        }

        @Override
        protected UserAgent createUserAgent() {
            return new SVGAbstractTranscoderUserAgent() {
                @Override
                public ExternalResourceSecurity getExternalResourceSecurity(ParsedURL resource, ParsedURL document) {
                    return new NoLoadExternalResourceSecurity();
                }
            };
        }

        @Override
        public BufferedImage createImage(int width, int height) {
            return new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        }

        @Override
        public void writeImage(BufferedImage image, TranscoderOutput output) {
            result = image;
        }
    }

    private static void copyExactly(InputStream source, Path input, long byteCount) throws IOException {
        try (OutputStream destination = Files.newOutputStream(input)) {
            byte[] buffer = new byte[8192];
            long remaining = byteCount;
            while (remaining > 0) {
                int count = source.read(buffer, 0, (int) Math.min(remaining, buffer.length));
                if (count <= 0) {
                    throw new IOException("Unexpected end of cover source");
                }
                destination.write(buffer, 0, count);
                remaining -= count;
            }
            if (source.read() != -1) {
                throw new IOException("Cover source length mismatch");
            }
        }
    }

    private static BufferedImage pdfPage(Path input) throws IOException {
        try (PDDocument document = Loader.loadPDF(input.toFile(),
                MemoryUsageSetting.setupTempFileOnly(MAX_SOURCE_BYTES).streamCache)) {
            if (document.isEncrypted() || document.getNumberOfPages() == 0) {
                throw new IOException("Cover PDF is encrypted or empty");
            }
            PDRectangle box = document.getPage(0).getCropBox();
            float width = box.getWidth();
            float height = box.getHeight();
            if (!Float.isFinite(width) || !Float.isFinite(height) || width <= 0 || height <= 0) {
                throw new IOException("Invalid cover page size");
            }
            PDFRenderer renderer = new PDFRenderer(document);
            renderer.setSubsamplingAllowed(true);
            renderer.setAnnotationsFilter(annotation -> false);
            float scale = PDF_RENDER_EDGE / Math.max(width, height);
            if (!Float.isFinite(scale)) {
                throw new IOException("Invalid cover page scale");
            }
            return renderer.renderImage(0, scale, ImageType.RGB);
        }
    }

    /** Area averaging retains low-coverage strokes when reducing the supersampled page. */
    private static BufferedImage downsamplePdf(BufferedImage source) {
        int sourceWidth = source.getWidth();
        int sourceHeight = source.getHeight();
        double scale = Math.min(1d, (double) COVER_EDGE / Math.max(sourceWidth, sourceHeight));
        int width = Math.max(1, (int) Math.round(sourceWidth * scale));
        int height = Math.max(1, (int) Math.round(sourceHeight * scale));
        var thumbnail = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < height; y++) {
            int top = y * sourceHeight / height;
            int bottom = (y + 1) * sourceHeight / height;
            for (int x = 0; x < width; x++) {
                int left = x * sourceWidth / width;
                int right = (x + 1) * sourceWidth / width;
                int red = 0;
                int green = 0;
                int blue = 0;
                int darkestNeutral = 255;
                for (int sy = top; sy < bottom; sy++) {
                    for (int sx = left; sx < right; sx++) {
                        int pixel = source.getRGB(sx, sy);
                        int r = (pixel >>> 16) & 255;
                        int g = (pixel >>> 8) & 255;
                        int b = pixel & 255;
                        red += r;
                        green += g;
                        blue += b;
                        if (isNeutral(r, g, b)) {
                            darkestNeutral = Math.min(darkestNeutral, (r + g + b + 1) / 3);
                        }
                    }
                }
                int count = (right - left) * (bottom - top);
                int averageRed = (red + count / 2) / count;
                int averageGreen = (green + count / 2) / count;
                int averageBlue = (blue + count / 2) / count;
                int average = (averageRed + averageGreen + averageBlue + 1) / 3;
                int localContrast = average - darkestNeutral;
                // Retain fine gray strokes on near-white paper, while leaving solid tones and colored ink intact.
                if (average >= 230 && localContrast >= 12 && isNeutral(averageRed, averageGreen, averageBlue)) {
                    int retained = Math.min(32, (localContrast + 1) / 2);
                    averageRed -= retained;
                    averageGreen -= retained;
                    averageBlue -= retained;
                }
                thumbnail.setRGB(x, y, (averageRed << 16) | (averageGreen << 8) | averageBlue);
            }
        }
        return thumbnail;
    }

    private static boolean isNeutral(int red, int green, int blue) {
        int brightest = Math.max(red, Math.max(green, blue));
        int darkest = Math.min(red, Math.min(green, blue));
        return brightest - darkest <= 16;
    }

    private static BufferedImage imageFrame(Path input, String contentType, int target) throws IOException {
        try (var imageInput = new FileImageInputStream(input.toFile())) {
            var readers = ImageIO.getImageReaders(imageInput);
            if (!readers.hasNext()) {
                throw new IOException("No cover image decoder");
            }
            ImageReader reader = readers.next();
            try {
                if (!contentType.substring("image/".length()).equalsIgnoreCase(reader.getFormatName())) {
                    throw new IOException("Cover image format mismatch");
                }
                reader.setInput(imageInput, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                int edge = Math.max(width, height);
                if (width <= 0 || height <= 0 || edge > MAX_IMAGE_EDGE
                        || (long) width * height > MAX_IMAGE_PIXELS) {
                    throw new IOException("Cover image dimensions exceed limit");
                }
                int step = Math.max(1, edge / target);
                var readParam = reader.getDefaultReadParam();
                readParam.setSourceSubsampling(step, step, 0, 0);
                return reader.read(0, readParam);
            } finally {
                reader.dispose();
            }
        }
    }

    static byte[] localThumbnail(byte[] png) throws IOException {
        try (var input = new java.io.ByteArrayInputStream(png); var output = new ByteArrayOutputStream()) {
            var image = ImageIO.read(input);
            if (image == null || !ImageIO.write(fit(image, 640), "png", output)) {
                throw new IOException("Invalid page");
            }
            return output.toByteArray();
        }
    }

    private static BufferedImage fit(BufferedImage source, int edge) {
        double scale = Math.min(1d, (double) edge / Math.max(source.getWidth(), source.getHeight()));
        int width = Math.max(1, (int) Math.round(source.getWidth() * scale));
        int height = Math.max(1, (int) Math.round(source.getHeight() * scale));
        BufferedImage cover = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = cover.createGraphics();
        try {
            graphics.setColor(Color.WHITE);
            graphics.fillRect(0, 0, width, height);
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            graphics.drawImage(source, 0, 0, width, height, null);
            return cover;
        } finally {
            graphics.dispose();
        }
    }
}
