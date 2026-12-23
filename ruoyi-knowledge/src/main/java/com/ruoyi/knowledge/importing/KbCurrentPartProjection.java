package com.ruoyi.knowledge.importing;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.domain.KbQuestion;
import com.ruoyi.knowledge.html.KbHtmlCodec;
import com.ruoyi.knowledge.importing.mapper.QuestionSharedContentMapper;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Reuse intake's renderer to check the current public revision. No solution or source snapshot is returned. */
@Component
public class KbCurrentPartProjection {
    private final QuestionSharedContentMapper content;
    private final KbHtmlCodec html;

    public KbCurrentPartProjection(QuestionSharedContentMapper content, KbHtmlCodec html) {
        this.content = content;
        this.html = html;
    }

    public record Body(String stemHtml, String partHtml, List<String> partKeys, List<String> assetIds, String missing) {
        private static Body invalid(String reason) {
            return new Body(null, null, List.of(), List.of(), reason);
        }
    }

    public Body read(KbQuestion question, String partKey) {
        try {
            var original = Jsoup.parseBodyFragment(question.getStemHtml());
            original.outputSettings().prettyPrint(false);
            if (!original.select("[data-part=answer],[data-part=analysis]").isEmpty()) {
                return Body.invalid("PART_PROJECTION_INVALID");
            }
            var doc = Jsoup.parseBodyFragment(html.sanitize(original.body()));
            doc.outputSettings().prettyPrint(false);
            var body = doc.body();
            var group = body.selectFirst("[data-kb-role=group]");
            List<String> keys = List.of();
            if (group != null && question.getContentRevisionId() != null && question.getV2RecordJson() != null) {
                var head = content.publicHead(question.getId());
                if (head == null || !question.getContentRevisionId().equals(head.revisionId())) {
                    return Body.invalid("CONTENT_REVISION_CHANGED");
                }
                String raw = content.revision(head.id(), head.revisionId());
                if (raw == null) { return Body.invalid("CONTENT_REVISION_MISSING"); }
                var snapshot = QuestionV2Validator.JSON.readTree(raw);
                var stored = QuestionV2Validator.JSON.readTree(question.getV2RecordJson());
                if (!snapshot.path("items").isArray() || !snapshot.path("items").equals(stored.path("items"))
                        || !sameMarkup(QuestionV2IntakeContent.region(snapshot, "stemHtml", html), body.html())) {
                    return Body.invalid("PART_PROJECTION_INVALID");
                }
                keys = group.children().eachAttr("data-item-key");
            }
            String part = null;
            if (partKey != null) {
                int index = keys.indexOf(partKey);
                if (index < 0) { return Body.invalid("PART_NOT_FOUND"); }
                // Intake places the common material before the final group. Do not drop or reorder a trailing block.
                if (group.parent() != body || group != body.lastElementChild()) {
                    return Body.invalid("PART_PROJECTION_INVALID");
                }
                var selected = group.child(index);
                part = selected.html();
                group.replaceWith(selected.clone());
            }
            var visible = new LinkedHashSet<String>();
            Set<String> linked = new LinkedHashSet<>();
            if (question.getAssetIds() != null) { question.getAssetIds().forEach(id -> linked.add(id.toString())); }
            for (Element image : body.select("img")) {
                String src = image.attr("src");
                if (!src.startsWith("kb-asset:")) { return Body.invalid("PART_PROJECTION_INVALID"); }
                String id = src.substring("kb-asset:".length());
                if (!linked.contains(id) || image.hasAttr("data-asset-id") && !id.equals(image.attr("data-asset-id"))) {
                    return Body.invalid("PART_PROJECTION_INVALID");
                }
                visible.add(id);
            }
            if (partKey != null) { body.lastElementChild().remove(); }
            return new Body(body.html(), part, keys, List.copyOf(visible), null);
        } catch (ServiceException | JacksonException invalid) {
            return Body.invalid("PART_PROJECTION_INVALID");
        }
    }

    // The intake renderer indents blocks. Compare the same serialization without flattening text, assets or options.
    private static boolean sameMarkup(String expected, String actual) {
        return expected.equals(actual) || Jsoup.parseBodyFragment(expected).body().html()
                .equals(Jsoup.parseBodyFragment(actual).body().html());
    }
}
