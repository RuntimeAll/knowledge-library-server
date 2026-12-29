package com.ruoyi.knowledge.personalquestion;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.html.KbHtmlCodec;
import com.ruoyi.knowledge.html.KbHtmlLayout;
import com.ruoyi.knowledge.personalquestion.PersonalQuestionModels.Content;
import com.ruoyi.knowledge.personalquestion.PersonalQuestionModels.Intake;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import tools.jackson.databind.json.JsonMapper;

/** Personal images stay in the private revision and never introduce public asset links. */
final class PersonalIntakeContent {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final KbHtmlCodec html;
    private int remaining = 2 * PersonalQuestionModels.MAX_HTML;
    private long pixels = 12_000_000;
    private int imageLimit = 64;

    PersonalIntakeContent(KbHtmlCodec html) {
        this.html = html;
    }

    static String requestHash(Intake request) {
        return PersonalQuestionSnapshot.stemHash(JSON.writeValueAsString(request));
    }

    static String fingerprint(String subject, String questionType, Content data) {
        // Preserve the historical unanswered hash, even when the answer arrives first.
        String fields = JSON.writeValueAsString(Arrays.asList(subject, questionType, data.stemHtml(), null, null));
        return PersonalQuestionSnapshot.stemHash(fields);
    }

    Content prepare(String title, String stem, String answer, String analysis) {
        String cleanStem = part(stem, "stem");
        String cleanAnswer = part(answer, "answer");
        String cleanAnalysis = part(analysis, "analysis");
        if (cleanStem == null || title == null || title.isBlank()) {
            throw new ServiceException("个人题需要标题和题干", 400);
        }
        Element body = Jsoup.parseBodyFragment(cleanStem).body();
        if (body.text().isBlank() && body.selectFirst("img,svg,[data-latex]") == null) {
            throw new ServiceException("个人题干不能为空", 400);
        }
        KbHtmlLayout.validateParts(cleanStem, cleanAnswer, cleanAnalysis);
        return new Content(title.strip(), cleanStem, body.text(), cleanAnswer, cleanAnalysis);
    }

    private String part(String value, String kind) {
        if (value == null || value.isBlank()) return null;
        if (value.length() > PersonalQuestionModels.MAX_HTML || (remaining -= value.length()) < 0) {
            throw new ServiceException("请压缩个人题配图后重试", 400);
        }
        var source = Jsoup.parseBodyFragment(value);
        source.outputSettings().prettyPrint(false);
        Element field = source.body().attr("data-part", kind);
        List<String> images = new ArrayList<>();
        for (Element image : field.select("img")) {
            String src = image.attr("src");
            if (image.hasAttr("data-asset-id") || --imageLimit < 0) throw badImage();
            validateImage(src);
            images.add(src);
            // Feed only local placeholders through the existing strict, shared HTML policy.
            image.attr("src", "kb-asset:" + images.size());
        }
        for (Element math : field.select("span[data-tex]:not([data-latex])")) {
            math.attr("data-latex", math.attr("data-tex"));
        }
        String clean = html.sanitize(field);
        if (images.isEmpty()) return clean;
        var doc = Jsoup.parseBodyFragment(clean);
        doc.outputSettings().prettyPrint(false);
        int index = 0;
        for (Element image : doc.select("img")) {
            if (!image.attr("src").equals("kb-asset:" + (index + 1)) || index == images.size()) throw badImage();
            image.attr("src", images.get(index++));
        }
        if (index != images.size()) throw badImage();
        return doc.body().html();
    }

    private void validateImage(String src) {
        String type = src.startsWith("data:image/png;base64,") ? "png" :
                src.startsWith("data:image/jpeg;base64,") ? "jpeg" : null;
        if (type == null) throw badImage();
        try {
            byte[] bytes = Base64.getDecoder().decode(src.substring(src.indexOf(',') + 1));
            try (var in = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
                var readers = ImageIO.getImageReaders(in);
                if (!readers.hasNext()) throw badImage();
                var reader = readers.next();
                try {
                    if (!type.equalsIgnoreCase(reader.getFormatName())) throw badImage();
                    reader.setInput(in, true, true);
                    long count = (long) reader.getWidth(0) * reader.getHeight(0);
                    if (count < 1 || (pixels -= count) < 0 || reader.read(0) == null) throw badImage();
                } finally {
                    reader.dispose();
                }
            }
        } catch (IOException | IllegalArgumentException invalid) {
            throw badImage();
        }
    }

    private static ServiceException badImage() {
        return new ServiceException("个人题图须为有效的内嵌 PNG 或 JPEG，不能使用外链和其他题目的资源编号", 400);
    }
}
