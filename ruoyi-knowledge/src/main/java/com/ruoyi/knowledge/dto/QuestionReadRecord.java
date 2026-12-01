package com.ruoyi.knowledge.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.domain.KbQuestion;
import com.ruoyi.knowledge.html.KbHtmlLayout;
import com.ruoyi.knowledge.importing.dto.KbRecordsRequest.Option;
import java.util.List;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;

/** Current, read-only record fields shared with the structured intake format. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record QuestionReadRecord(String questionId, String rowVersion, Metadata metadata, String stemHtml,
                                 String answerHtml, String analysisHtml, List<Option> options) {
    public static final String VERSION = "question-detail/v1";

    public record Metadata(String title, String subject, String questionType, String difficulty,
                           String contentKind, List<String> kpIds, java.math.BigDecimal difficultyCoefficient) { }

    public static QuestionReadRecord from(KbQuestion question) {
        var metadata = new Metadata(question.getTitle(), question.getSubject(), question.getQuestionType(),
                question.getDifficulty(), question.getContentKind(), question.getKpIds().stream()
                        .map(String::valueOf).toList(), question.getDifficultyCoefficient());
        String stem = question.getStemHtml();
        List<Option> options = null;
        if ("CHOICE".equals(question.getQuestionType()) && stem != null) {
            var document = Jsoup.parseBodyFragment(stem);
            document.outputSettings().prettyPrint(false);
            var body = document.body();
            var container = body.selectFirst("[data-kb-role=options]");
            if (container != null && container.parent() == body && isLastBlock(container)
                    && !"GROUP".equals(question.getUnitKind()) && hasValidOptions(body)) {
                options = container.children().stream()
                        .map(child -> new Option(child.attr("data-option-key"), null, child.html())).toList();
                container.remove();
                stem = body.html();
            }
        }
        return new QuestionReadRecord(question.getId().toString(), question.getRowVersion().toString(),
                metadata, stem, question.getAnswerHtml(), question.getAnalysisHtml(), options);
    }

    private static boolean isLastBlock(Element container) {
        for (Node node = container.nextSibling(); node != null; node = node.nextSibling()) {
            if (!(node instanceof TextNode text) || !text.isBlank()) return false;
        }
        return true;
    }

    private static boolean hasValidOptions(Element body) {
        try {
            return KbHtmlLayout.inspect(body).options();
        } catch (ServiceException invalidLayout) {
            // Historic markup can remain readable even when it has no usable option boundaries.
            return false;
        }
    }
}
