package com.ruoyi.knowledge.importing;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.importing.dto.KbRecordsRequest;
import com.ruoyi.knowledge.importing.dto.QuestionIntakeEnvelope;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.cfg.CoercionAction;
import tools.jackson.databind.cfg.CoercionInputShape;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.type.LogicalType;

/** 新录题入口的资料质量门禁。字典、资产状态、并发和原子写入仍由既有导入业务执行。 */
@Component
public class QuestionIntakeValidator {
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .withCoercionConfig(LogicalType.Textual, c -> {
                for (var t : List.of(CoercionInputShape.Integer, CoercionInputShape.Float, CoercionInputShape.Boolean))
                    c.setCoercion(t, CoercionAction.Fail);
            }).withCoercionConfig(LogicalType.Boolean, c -> {
                for (var t : List.of(CoercionInputShape.Integer, CoercionInputShape.Float, CoercionInputShape.String, CoercionInputShape.EmptyString))
                    c.setCoercion(t, CoercionAction.Fail);
            }).build();
    private static final Pattern ORIGINAL_NUMBER = Pattern.compile("(?:第\\s*)?([0-9]+)(?:\\s*题|[.．、])?");
    private static final Pattern SOURCE_LABEL = Pattern.compile("^(?:【([^】]+)】|\\[([^\\]]+)\\]|（([^）]+)）|\\(([^)]+)\\))");
    private static final Set<String> SUBJECTS = Set.of("MATH", "SCIENCE");
    private static final Set<String> EXERCISE_TYPES = Set.of("CHOICE", "FILL", "CALCULATION", "APPLICATION", "SOLVING", "INQUIRY", "OTHER");
    private static final Set<String> KNOWLEDGE_TYPES = Set.of("KNOWLEDGE_EXPLANATION", "KNOWLEDGE_REVIEW");

    public QuestionIntakeEnvelope parse(byte[] json) {
        if (json == null || json.length == 0) throw invalid("录题 JSON 为空");
        try {
            JsonNode root = JSON.readTree(json);
            if (root == null || !root.isObject()) throw invalid("录题信封必须为 JSON 对象");
            if (root.path("localResources").isNull()) throw invalid("localResources 须省略或使用数组");
            for (var entry : root.path("intake")) {
                rejectExplicitNulls(entry);
                rejectExplicitNulls(entry.path("sourceRef"));
            }
            JsonNode request = root.path("request");
            verifyId(request.path("sourceId"), false);
            for (var resource : request.path("resources")) verifyId(resource.path("assetId"), false);
            for (var record : request.path("records")) {
                for (String field : List.of("questionId", "parentId")) verifyId(record.path(field), false);
                verifyId(record.path("rowVersion"), true);
                for (String field : List.of("kpIds", "auxiliaryParentIds"))
                    for (var id : record.path("metadata").path(field)) verifyId(id, false);
                var columns = record.path("columns");
                if (columns.isString()) throw invalid("columns 必须为整数");
            }
            return JSON.treeToValue(root, QuestionIntakeEnvelope.class);
        } catch (JacksonException ex) {
            throw invalid("录题 JSON 存在重复字段、未定义字段、格式或字段类型错误");
        }
    }

    private static void rejectExplicitNulls(JsonNode object) {
        if (object.properties().stream().anyMatch(p -> p.getValue().isNull()))
            throw invalid("intake 与 sourceRef 的选填字段请省略或填写有效值");
    }

    private static void verifyId(JsonNode id, boolean version) {
        if (id.isMissingNode() || id.isNull()) return;
        if ((!id.isIntegralNumber() && !id.isString()) || !id.asString().matches(version ? "0|[1-9][0-9]{0,18}" : "[1-9][0-9]{0,18}"))
            throw invalid("编号和版本应为规范的十进制整数或数字字符串");
    }

    public void validate(QuestionIntakeEnvelope envelope) {
        if (envelope == null || !QuestionIntakeEnvelope.SCHEMA.equals(envelope.schemaVersion()))
            throw invalid("schemaVersion 应为 " + QuestionIntakeEnvelope.SCHEMA);
        if (envelope.localResources() != null && !envelope.localResources().isEmpty())
            throw invalid("localResources 仅用于本机，请先上传并绑定 request.resources，再移除本地清单");
        KbRecordsRequest request = envelope.request();
        if (request == null || !KbRecordsRequest.SCHEMA.equals(request.schemaVersion()) || blank(request.idempotencyKey())
                || request.idempotencyKey().length() > 128) throw invalid("缺少正确的 request 版本或 1 至 128 字符的幂等键");
        if (request.records() == null || request.records().isEmpty() || request.records().size() > 200)
            throw invalid("request.records 应包含 1 至 200 条题目");
        if (envelope.intake() == null || envelope.intake().size() != request.records().size())
            throw invalid("intake 须与 records 一一对应");
        Map<String, QuestionIntakeEnvelope.Entry> evidence = new HashMap<>();
        for (var entry : envelope.intake()) {
            validateEvidence(entry);
            if (evidence.putIfAbsent(entry.clientKey(), entry) != null) throw invalid("intake.clientKey 重复");
        }
        Map<String, Long> assets = new HashMap<>();
        for (var asset : orEmpty(request.resources())) {
            if (asset == null || blank(asset.key()) || !asset.key().matches("[A-Za-z0-9._/-]{1,160}")
                    || asset.key().startsWith("/") || List.of(asset.key().split("/")).contains("..")
                    || asset.assetId() == null || asset.assetId() <= 0 || assets.putIfAbsent(asset.key(), asset.assetId()) != null)
                throw invalid("request.resources 缺少唯一合法图别名或有效的资产编号");
        }
        Set<String> usedAssets = new HashSet<>();
        for (var record : request.records()) {
            if (record == null || blank(record.clientKey()) || record.clientKey().length() > 160)
                throw invalid("records 缺少 1 至 160 字符的 clientKey");
            var entry = evidence.remove(record.clientKey());
            if (entry == null) throw invalid("题目与来源的 clientKey 重复或缺少对应项");
            validateRecord(record, entry, assets, usedAssets);
        }
        if (!usedAssets.equals(assets.keySet())) throw invalid("有已登记的图别名未出现在题目任何位置");
    }

    private void validateEvidence(QuestionIntakeEnvelope.Entry entry) {
        if (entry == null || blank(entry.clientKey()) || entry.sourceRef() == null
                || blank(entry.sourceRef().input()) || blank(entry.sourceRef().locator()) || entry.sourceHasFigure() == null)
            throw invalid("录题来源缺少 clientKey、原件、页码/图名或有无题图声明");
        optionalText(entry.sourceRef().originalNumber(), "原题号");
        optionalText(entry.sourceRef().sourceText(), "原出处");
        optionalText(entry.grade(), "年级");
        optionalText(entry.chapter(), "章节");
        for (var labels : List.of(orEmpty(entry.commonErrors()), orEmpty(entry.tags()))) {
            if (labels.stream().anyMatch(QuestionIntakeValidator::blank) || new HashSet<>(labels).size() != labels.size())
                throw invalid("易错点和标签须为非空、互异的文字");
        }
        if (entry.extra() != null && entry.extra().entrySet().stream().anyMatch(kv -> blank(kv.getKey()) || blank(kv.getValue())))
            throw invalid("补充信息的键和值须为非空文字");
    }

    private void validateRecord(KbRecordsRequest.Record r, QuestionIntakeEnvelope.Entry entry,
                                Map<String, Long> assets, Set<String> used) {
        var m = r.metadata();
        if (m == null || blank(m.subject()) || !SUBJECTS.contains(m.subject()) || blank(m.questionType())
                || !(EXERCISE_TYPES.contains(m.questionType()) || KNOWLEDGE_TYPES.contains(m.questionType())))
            throw invalid("须选择支持的学科、题型");
        if (("KNOWLEDGE".equals(m.contentKind()) && !KNOWLEDGE_TYPES.contains(m.questionType()))
                || ("EXERCISE".equals(m.contentKind()) && !EXERCISE_TYPES.contains(m.questionType())))
            throw invalid("内容种类与题型不匹配");
        if (!blank(m.contentKind()) && !Set.of("EXERCISE", "KNOWLEDGE").contains(m.contentKind()))
            throw invalid("内容种类无效");
        if (!blank(m.difficulty()) && !Set.of("EASY", "MEDIUM", "HARD").contains(m.difficulty()))
            throw invalid("难度须为有效分类");
        if (m.kpIds() == null || m.kpIds().stream().anyMatch(k -> k == null || k <= 0)
                || new HashSet<>(m.kpIds()).size() != m.kpIds().size()) throw invalid("考点须为不重复的有效编号数组");
        if (m.kpIds().isEmpty() ? blank(entry.missingKnowledgePointReason()) : entry.missingKnowledgePointReason() != null)
            throw invalid("未选考点须填原因，已选考点请移除原待补原因");
        if ("CHOICE".equals(m.questionType()) != (r.options() != null)) throw invalid("选择题须有独立选项");
        if (r.columns() != null && (r.items() == null || r.columns() < 2 || r.columns() > 4))
            throw invalid("columns 只用于成组小问，可选 2 至 4");
        if ((r.items() != null && m.unitKind() != null && !"GROUP".equals(m.unitKind()))
                || (r.options() != null && m.unitKind() != null && !"SINGLE".equals(m.unitKind())))
            throw invalid("题目结构与 unitKind 声明不一致");
        var stem = fragment(r.stem(), r.stemHtml(), true, assets, used);
        checkExternalLabels(stem.text(), entry.sourceRef());
        boolean figure = stem.figure();
        fragment(r.answer(), r.answerHtml(), false, assets, used);
        fragment(r.analysis(), r.analysisHtml(), false, assets, used);
        if (r.options() != null) {
            if (r.options().size() < 2 || r.options().size() > 26 || r.items() != null) throw invalid("独立选择题须有 2 至 26 个选项");
            Set<String> keys = new HashSet<>();
            for (var option : r.options()) {
                if (option == null || blank(option.key()) || !option.key().matches("[A-Z]") || !keys.add(option.key()))
                    throw invalid("选项标识应为唯一的 A 至 Z");
                figure |= fragment(option.text(), option.html(), true, assets, used).figure();
            }
        }
        if (r.items() != null) {
            if (r.items().size() < 2 || r.items().size() > 200) throw invalid("成组须有 2 至 200 个小问");
            Set<String> keys = new HashSet<>();
            for (var item : r.items()) {
                if (item == null || blank(item.key()) || !item.key().matches("[A-Za-z0-9._-]{1,64}") || !keys.add(item.key()))
                    throw invalid("小问标识无效或重复");
                figure |= fragment(item.stem(), item.stemHtml(), true, assets, used).figure();
                fragment(item.answer(), item.answerHtml(), false, assets, used);
                fragment(item.analysis(), item.analysisHtml(), false, assets, used);
            }
        }
        if (figure != entry.sourceHasFigure()) throw invalid("题干、小问或选项的配图与原件声明不一致");
    }

    private record Part(String text, boolean figure) { }

    private Part fragment(String text, String html, boolean required, Map<String, Long> assets, Set<String> used) {
        if (text != null && html != null) throw invalid("同一区域只能提供文本或 HTML 中的一种");
        if (html == null) {
            if (required && blank(text)) throw invalid("题干、选项或小问内容为空");
            return new Part(text, false);
        }
        Element body = Jsoup.parseBodyFragment(html).body();
        var images = body.select("img");
        for (Element image : images) {
            String src = image.attr("src");
            if (src.startsWith("kb-asset:")) {
                String id = src.substring("kb-asset:".length());
                if (!id.matches("[1-9][0-9]{0,18}") || !id.equals(image.attr("data-asset-id")))
                    throw invalid("题图的资产编号不一致");
            } else {
                Long id = assets.get(src);
                if (id == null || (image.hasAttr("data-asset-id") && !id.toString().equals(image.attr("data-asset-id"))))
                    throw invalid("题图缺少对应资源，或别名与资产编号不一致");
                used.add(src);
            }
        }
        boolean figure = !images.isEmpty();
        for (Element svg : body.select("svg")) {
            svg.select("title,desc,defs,clipPath,metadata,mask,marker,pattern,symbol").remove();
            figure |= svg.selectFirst("path,circle,line,ellipse,polygon,polyline,rect") != null || !svg.select("text").text().isBlank();
            svg.remove();
        }
        boolean formula = body.select("span[data-latex]").stream().anyMatch(span -> !blank(span.attr("data-latex")));
        String words = body.wholeText().strip();
        if (required && blank(words) && !figure && !formula) throw invalid("题干、选项或小问缺少可读内容");
        return new Part(words, figure);
    }

    private void checkExternalLabels(String stem, QuestionIntakeEnvelope.SourceRef source) {
        if (stem == null) return;
        String words = stem.stripLeading();
        if (source.originalNumber() != null) {
            Matcher number = ORIGINAL_NUMBER.matcher(source.originalNumber().strip());
            if (number.matches()) {
                String n = number.group(1);
                if (Pattern.compile("^(?:第\\s*" + n + "\\s*题\\s*[:：、.．]|" + n + "\\s*[.．、](?!\\s*\\d))").matcher(words).find())
                    throw invalid("题干保留了原件的外层题号");
            }
        }
        if (source.sourceText() != null) {
            String sourceText = source.sourceText().strip();
            var wrapped = SOURCE_LABEL.matcher(sourceText);
            if (wrapped.matches()) sourceText = label(wrapped);
            var prefix = SOURCE_LABEL.matcher(words);
            if (prefix.find() && label(prefix).equals(sourceText)) throw invalid("题干保留了已登记的出处标签");
        }
    }

    private static String label(Matcher match) {
        for (int i = 1; i <= match.groupCount(); i++)
            if (match.group(i) != null) return match.group(i).strip();
        throw new IllegalStateException("来源标签未匹配");
    }

    private static boolean blank(String value) { return value == null || value.isBlank(); }
    private static void optionalText(String value, String name) {
        if (value != null && value.isBlank()) throw invalid(name + " 不能为空白");
    }
    private static <T> List<T> orEmpty(List<T> values) { return values == null ? List.of() : values; }
    private static ServiceException invalid(String message) { return new ServiceException(message, 400); }
}
