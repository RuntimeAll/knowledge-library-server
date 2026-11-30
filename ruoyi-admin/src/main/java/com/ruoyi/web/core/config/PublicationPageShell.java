package com.ruoyi.web.core.config;

import com.ruoyi.knowledge.publication.PublicationProperties;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/** Optional current Vite entrypoint, separate from a publication's immutable archived HTML. */
@Component
public class PublicationPageShell {
    private static final int MAX_BYTES = 64 * 1024;
    private static final Pattern ENTRY = Pattern.compile(
            "(?:src|href)=\"/publication-static/assets/([A-Za-z0-9][A-Za-z0-9._-]*-[A-Za-z0-9_-]{6,}\\.(?:js|css))\"");
    private final PublicationProperties properties;

    public PublicationPageShell(PublicationProperties properties) { this.properties = properties; }

    public byte[] read() {
        String directory = properties.getStaticDirectory();
        if (directory == null || directory.isBlank()) { return null; }
        Path root = Path.of(directory);
        try (var stream = Files.newInputStream(root.resolve("publication.html"), LinkOption.NOFOLLOW_LINKS)) {
            byte[] html = stream.readNBytes(MAX_BYTES + 1);
            if (html.length > MAX_BYTES) { return null; }
            var references = ENTRY.matcher(new String(html, StandardCharsets.UTF_8));
            boolean script = false;
            while (references.find()) {
                String name = references.group(1);
                if (name.contains("..") || !Files.isRegularFile(root.resolve("assets").resolve(name), LinkOption.NOFOLLOW_LINKS)) {
                    return null;
                }
                script |= name.endsWith(".js");
            }
            return script ? html : null;
        } catch (IOException e) {
            return null;
        }
    }
}
