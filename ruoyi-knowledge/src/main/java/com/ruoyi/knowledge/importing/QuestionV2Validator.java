package com.ruoyi.knowledge.importing;

import com.ruoyi.common.exception.ServiceException;
import java.math.BigDecimal;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.springframework.stereotype.Component;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
public class QuestionV2Validator {
    public static final String SCHEMA = "question-intake/v2";
    static final String INDEX_VERSION = "question-index/v2";
    private static final String RECORD_SCHEMA = "kb-question-records/v2";
    private static final Set<String> TYPES = Set.of("CHOICE", "FILL", "CALCULATION", "APPLICATION", "SOLVING",
            "INQUIRY", "OTHER", "KNOWLEDGE_EXPLANATION", "KNOWLEDGE_REVIEW");
    private static final Set<String> CLEARABLE = Set.of("answerHtml", "analysisHtml", "options", "items");
    static final List<String> DERIVATION_FIELDS =
            List.of("parentId", "expectedParentRowVersion", "expectedParentContentHash", "derivation");
    private static final int MAX_AUXILIARY_PARENTS = 999;
    private static final BigDecimal MAX_SCORE = new BigDecimal("99999.99");

    static final JsonMapper JSON = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

    public record Input(JsonNode request, Map<String, JsonNode> evidence, Map<String, Long> resources) {}

    record Derivation(String operation, String changeNote, String preservedNote, List<Long> auxiliaryParentIds) {}

    public Input validate(JsonNode envelope) {
        fields(envelope, "信封", "schemaVersion request intake");
        require(SCHEMA.equals(envelope.path("schemaVersion").asString()), "信封.schemaVersion");
        JsonNode request = envelope.path("request");
        fields(request, "request", "schemaVersion idempotencyKey sourceId origin records resources");
        require(RECORD_SCHEMA.equals(request.path("schemaVersion").asString()), "request.schemaVersion");
        text(request.path("idempotencyKey"), 128, "request.idempotencyKey");
        if (request.has("sourceId")) id(request.path("sourceId"), false, "request.sourceId");
        if (request.has("origin")) text(request.path("origin"), 150, "request.origin");
        JsonNode records = request.path("records");
        require(records.isArray() && records.size() >= 1 && records.size() <= 200, "request.records 须为 1 至 200 道");
        JsonNode intake = envelope.path("intake");
        require(intake.isArray() && intake.size() == records.size(), "intake 须与 records 一一对应");
        Map<String, JsonNode> evidence = new LinkedHashMap<>();
        for (JsonNode entry : intake) {
            fields(entry, "intake", "clientKey sourceHasFigure sourceRef missingKnowledgePointReason examOccurrence grade chapter tags commonErrors");
            String key = text(entry.path("clientKey"), 160, "intake.clientKey");
            require(evidence.putIfAbsent(key, entry) == null, key + " 有重复证据");
            evidence(entry, key, request.has("sourceId"));
        }
        Map<String, Long> resources = resources(request);
        Set<String> keys = new HashSet<>();
        Set<String> used = new HashSet<>();
        for (JsonNode record : records) {
            String key = text(record.path("clientKey"), 160, "records.clientKey");
            require(keys.add(key) && evidence.containsKey(key), key + " 须对应唯一 intake");
            validateRecord(record, evidence.get(key), request, resources, used, key);
        }
        require(used.equals(resources.keySet()), "resources 有未使用图件");
        return new Input(request, Map.copyOf(evidence), Map.copyOf(resources));
    }

    private static Map<String, Long> resources(JsonNode request) {
        Map<String, Long> resources = new LinkedHashMap<>();
        if (!request.has("resources")) return resources;
        var entries = request.path("resources");
        require(entries.isArray() && entries.size() <= 100, "resources 须为数组且最多 100 项");
        for (JsonNode entry : entries) {
            fields(entry, "resources", "key assetId");
            String key = text(entry.path("key"), 160, "resources.key");
            require(key.matches("[A-Za-z0-9._/-]+") && !key.startsWith("/") && !List.of(key.split("/")).contains(".."),
                    "resources.key 须为相对路径");
            require(resources.putIfAbsent(key, id(entry.path("assetId"), false, "resources.assetId")) == null,
                    "resources.key 重复 " + key);
        }
        return resources;
    }

    private static void evidence(JsonNode entry, String key, boolean hasSource) {
        for (String field : List.of("grade", "chapter", "missingKnowledgePointReason")) {
            if (entry.has(field)) text(entry.path(field), 2_000, key + "." + field);
        }
        for (String field : List.of("tags", "commonErrors")) {
            if (entry.has(field)) labels(entry.path(field), key + "." + field);
        }
        if (entry.has("sourceHasFigure")) require(entry.path("sourceHasFigure").isBoolean(), key + ".sourceHasFigure");
        if (entry.has("sourceRef")) {
            JsonNode source = entry.path("sourceRef");
            fields(source, key + ".sourceRef", "input locator originalNumber sourceText");
            for (String field : List.of("input", "locator", "originalNumber", "sourceText")) {
                if (source.has(field) || "input".equals(field) || "locator".equals(field))
                    text(source.path(field), 2_000, key + ".sourceRef." + field);
            }
        }
        if (entry.has("examOccurrence")) require(hasSource, key + ".examOccurrence 须有 request.sourceId");
    }

    private static void validateRecord(JsonNode record, JsonNode evidence, JsonNode request, Map<String, Long> resources,
                                       Set<String> used, String key) {
        if (QuestionRelationshipRevision.INTENT.equals(record.path("intent").asString())) {
            validateRelationshipRevision(record, evidence, request, key);
            return;
        }
        fields(record, key, "clientKey intent creationKind questionId rowVersion parentId expectedParentRowVersion expectedParentContentHash derivation authorshipNote shortCalculationReason stem stemHtml answerHtml analysisHtml options items metadata clearFields");
        String intent = text(record.path("intent"), 16, key + ".intent");
        require(Set.of("create", "update", "derive").contains(intent), key + ".intent");
        boolean update = "update".equals(intent);
        boolean derive = "derive".equals(intent);
        if (update || derive) require(request.has("origin"), key + " 修订或派生须提供 request.origin");
        if (update) {
            id(record.path("questionId"), false, key + ".questionId");
            id(record.path("rowVersion"), true, key + ".rowVersion");
            require(List.of("stem", "answerHtml", "analysisHtml", "options", "items", "metadata", "clearFields")
                    .stream().anyMatch(record::has), key + " 缺少修订内容");
        } else {
            require(!record.has("questionId") && !record.has("rowVersion") && !record.has("clearFields"),
                    key + " 新题不能携带修订字段");
        }
        if (derive) {
            long parentId = id(record.path("parentId"), false, key + ".parentId");
            id(record.path("expectedParentRowVersion"), true, key + ".expectedParentRowVersion");
            require(record.path("expectedParentContentHash").isString() &&
                    record.path("expectedParentContentHash").asString().matches("[a-f0-9]{64}"), key + ".expectedParentContentHash");
            derivation(record, parentId, key);
        } else require(DERIVATION_FIELDS.stream().noneMatch(record::has),
                key + " 母题证据仅在派生时提交");
        String kind = record.path("creationKind").asString();
        if (record.has("creationKind") || !update) {
            require(derive ? "DERIVED".equals(kind)
                    : (update ? Set.of("DERIVED", "AUTHORED", "EXTRACTED") : Set.of("AUTHORED", "EXTRACTED")).contains(kind), key + ".creationKind");
        }
        if ("create".equals(intent) && "AUTHORED".equals(kind)) text(record.path("authorshipNote"), 2_000, key + ".authorshipNote");
        else require(!record.has("authorshipNote"), key + ".authorshipNote 仅原创题填写");
        if ("EXTRACTED".equals(kind) && !update) require(evidence.path("sourceRef").isObject()
                && evidence.path("sourceHasFigure").isBoolean(), key + " 转录须提供来源定位和有无图");
        require(record.has("stem") == record.has("stemHtml") && (update || record.has("stem")), key + " 须同时提供 stem 和 stemHtml");
        body(record, key);
        if (record.has("metadata") || !update) metadata(record.path("metadata"), key, !update);
        if (update) QuestionV2Extensions.validateCreateOnly(record.path("metadata"), key);
        else QuestionV2Extensions.validate(record.path("metadata"), kind, key);
        if (record.has("clearFields")) {
            JsonNode clear = record.path("clearFields");
            Set<String> seen = new HashSet<>();
            require(clear.isArray() && !clear.isEmpty(), key + ".clearFields");
            for (JsonNode name : clear) require(name.isString() && CLEARABLE.contains(name.asString())
                    && seen.add(name.asString()) && !record.has(name.asString()), key + ".clearFields." + name.asString());
        }
        Set<String> parts = structure(record, key, !update);
        if (record.has("shortCalculationReason")) {
            text(record.path("shortCalculationReason"), 1000, key + ".shortCalculationReason");
            require(!update && "CALCULATION".equals(record.path("metadata").path("questionType").asString())
                            && parts.size() <= 2,
                    key + ".shortCalculationReason 仅用于新录入的一道或两小题计算练习");
        }
        if (evidence.has("examOccurrence"))
            validateOccurrence(evidence.path("examOccurrence"), key, parts, !update || record.has("items"));
        Set<String> figures = new HashSet<>();
        figures(record, resources, figures, key);
        used.addAll(figures);
        if (!update && evidence.has("sourceHasFigure")) {
            require(evidence.path("sourceHasFigure").asBoolean() == hasQuestionFigure(record),
                    key + ".sourceHasFigure 与题面配图不一致");
        }
        if (record.has("stem") && evidence.path("sourceRef").isObject()) {
            checkExternalLabels(record.path("stem").asString(), evidence.path("sourceRef"), key);
        }
        if (record.path("metadata").path("kpIds").isArray() && record.path("metadata").path("kpIds").isEmpty())
            text(evidence.path("missingKnowledgePointReason"), 2_000, key + ".missingKnowledgePointReason");
    }

    private static void validateRelationshipRevision(JsonNode record, JsonNode evidence, JsonNode request, String key) {
        fields(record, key, "clientKey intent questionId rowVersion expectedContentRevisionId metadata");
        fields(evidence, key + ".intake", "clientKey missingKnowledgePointReason");
        require(request.has("origin") && !request.has("sourceId"), key + " 关系修订须指定 origin 且沿用原出处");
        id(record.path("questionId"), false, key + ".questionId");
        id(record.path("rowVersion"), true, key + ".rowVersion");
        id(record.path("expectedContentRevisionId"), false, key + ".expectedContentRevisionId");
        QuestionRelationshipRevision.validate(record.path("metadata"), evidence.path("missingKnowledgePointReason"),
                key + ".metadata");
    }

    static Derivation derivation(JsonNode record, long parentId, String key) {
        if (!record.has("derivation")) return new Derivation(null, "", "", List.of());

        JsonNode node = record.path("derivation");
        String path = key + ".derivation";
        fields(node, path, "operation changeNote preservedNote auxiliaryParentIds variantType");
        if (node.has("variantType")) QuestionV2Extensions.variantType(node.path("variantType"), path);
        String operation = text(node.path("operation"), 40, path + ".operation");
        require(operation.matches("[A-Z][A-Z0-9_]{0,39}"), path + ".operation 须为字典编码");
        String changeNote = text(node.path("changeNote"), 20_000, path + ".changeNote").strip();
        String preservedNote = text(node.path("preservedNote"), 20_000, path + ".preservedNote").strip();
        List<Long> auxiliary = new ArrayList<>();
        if (node.has("auxiliaryParentIds")) {
            JsonNode ids = node.path("auxiliaryParentIds");
            require(ids.isArray() && ids.size() <= MAX_AUXILIARY_PARENTS,
                    path + ".auxiliaryParentIds 须为数组且最多 999 项");
            Set<Long> seen = new HashSet<>();
            seen.add(parentId);
            for (JsonNode item : ids) {
                long auxiliaryId = id(item, false, path + ".auxiliaryParentIds");
                require(seen.add(auxiliaryId), path + ".auxiliaryParentIds 不得重复或包含主母题");
                auxiliary.add(auxiliaryId);
            }
        }
        return new Derivation(operation, changeNote, preservedNote, List.copyOf(auxiliary));
    }

    static Set<String> structure(JsonNode record, String key, boolean complete) {
        JsonNode metadata = record.path("metadata");
        require(!(record.has("items") && record.has("options")), key + " 小问与独立选项互斥");
        Set<String> parts = new HashSet<>();
        if (record.has("items")) {
            var items = record.path("items");
            require(items.isArray() && items.size() >= 2 && items.size() <= 200, key + ".items 须为 2 至 200 小问");
            for (JsonNode item : items) {
                fields(item, key + ".items", "key stem stemHtml answerHtml analysisHtml questionType options");
                String part = text(item.path("key"), 64, key + ".items.key");
                require(part.matches("[A-Za-z0-9._-]+") && parts.add(part), key + ".items.key 无效或重复 " + part);
                require(item.has("stem") && item.has("stemHtml"), key + "." + part + " 缺少双格式题干");
                String type = text(item.path("questionType"), 40, key + "." + part + ".questionType");
                require(TYPES.contains(type), key + "." + part + ".questionType");
                if ("CHOICE".equals(type)) options(item.path("options"), key + "." + part);
                else require(!item.has("options"), key + "." + part + " 仅选择题有选项");
                body(item, key + "." + part);
            }
        }
        if (record.has("options")) options(record.path("options"), key);
        if (complete) {
            boolean group = "GROUP".equals(metadata.path("unitKind").asString());
            boolean choice = "CHOICE".equals(metadata.path("questionType").asString());
            require(group == record.has("items") && (!group && choice) == record.has("options"), key + " 题型、题组与选项不一致");
        }
        return parts;
    }

    private static void body(JsonNode item, String key) {
        for (String field : List.of("stem", "stemHtml", "answerHtml", "analysisHtml"))
            if (item.has(field)) text(item.path(field), 120_000, key + "." + field);
        if (item.has("stem")) require(compact(item.path("stem").asString()).equals(compact(project(item.path("stemHtml").asString()))),
                key + ".stem 与 stemHtml 的数学或表格结构投影不一致");
    }

    private static void options(JsonNode options, String key) {
        require(options.isArray() && options.size() >= 2 && options.size() <= 26, key + ".options 须为 2 至 26 项");
        Set<String> keys = new HashSet<>();
        for (JsonNode option : options) {
            fields(option, key + ".options", "key text html");
            String optionKey = text(option.path("key"), 1, key + ".options.key");
            require(optionKey.matches("[A-Z]") && keys.add(optionKey), key + ".options.key 无效或重复 " + optionKey);
            require(option.has("text") || option.has("html"), key + "." + optionKey + " 缺少选项内容");
            if (option.has("text")) text(option.path("text"), 120_000, key + "." + optionKey + ".text");
            if (option.has("html")) text(option.path("html"), 120_000, key + "." + optionKey + ".html");
        }
    }

    private static void metadata(JsonNode node, String key, boolean complete) {
        fields(node, key + ".metadata", "contentKind subject questionType kpIds title difficulty difficultyCoefficient unitKind methods goalTypes difficultyLevel difficultySource primaryKpId chapterRefs contextType");
        require(node.size() > 0, key + ".metadata");
        if (complete || node.has("contentKind")) require(Set.of("EXERCISE", "KNOWLEDGE").contains(node.path("contentKind").asString()), key + ".contentKind");
        if (complete || node.has("subject")) require(node.path("subject").asString().matches("[A-Z][A-Z0-9_]{0,39}"), key + ".subject");
        if (complete || node.has("questionType")) require(TYPES.contains(node.path("questionType").asString()), key + ".questionType");
        if (node.has("contentKind") && node.has("questionType")) {
            require("KNOWLEDGE".equals(node.path("contentKind").asString()) == node.path("questionType").asString().startsWith("KNOWLEDGE_"),
                    key + " 内容类别与题型不一致");
        }
        if (node.has("unitKind")) require(Set.of("SINGLE", "GROUP").contains(node.path("unitKind").asString()), key + ".unitKind");
        if (node.has("title")) text(node.path("title"), 300, key + ".title");
        if (node.has("difficulty")) require(node.path("difficulty").asString().matches("[A-Z][A-Z0-9_]{0,39}"), key + ".difficulty");
        if (node.hasNonNull("difficultyCoefficient")) {
            JsonNode coefficient = node.get("difficultyCoefficient");
            require(coefficient.isNumber() && coefficient.decimalValue().signum() >= 0
                    && coefficient.decimalValue().compareTo(BigDecimal.ONE) <= 0,
                    key + ".metadata.difficultyCoefficient 须为 0 至 1 的数值");
        }
        if (complete || node.has("kpIds")) {
            JsonNode ids = node.path("kpIds");
            require(ids.isArray(), key + ".kpIds");
            Set<Long> seen = new HashSet<>();
            for (JsonNode value : ids) require(seen.add(id(value, false, key + ".kpIds")), key + ".kpIds 重复");
        }
        if (node.has("goalTypes") && !node.path("goalTypes").isNull()) labels(node.path("goalTypes"), key + ".goalTypes");
        if (node.has("methods") && !node.path("methods").isNull()) {
            require(node.path("methods").isArray(), key + ".methods");
            Set<JsonNode> seen = new HashSet<>();
            for (JsonNode method : node.path("methods")) {
                fields(method, key + ".methods", "name role methodCode");
                if (method.has("methodCode")) QuestionV2Extensions.code(method.path("methodCode"), key + ".methods.methodCode");
                text(method.path("name"), 2_000, key + ".methods.name");
                if (method.has("role")) require(Set.of("MAIN", "AUX").contains(method.path("role").asString()), key + ".methods.role");
                require(seen.add(method), key + ".methods 重复");
            }
        }
    }

    static void validateOccurrence(JsonNode node, String key, Set<String> parts, boolean checkParts) {
        fields(node, key + ".examOccurrence", "questionNo pageFrom pageTo score evidenceAssetId partScores");
        require(node.has("questionNo") || node.has("pageFrom"), key + ".examOccurrence 须有题号或页码");
        if (node.has("questionNo")) text(node.path("questionNo"), 64, key + ".questionNo");
        if (node.has("pageFrom")) require(node.path("pageFrom").isIntegralNumber()
                && node.path("pageFrom").canConvertToInt() && node.path("pageFrom").intValue() > 0, key + ".pageFrom");
        if (node.has("pageTo")) require(node.has("pageFrom") && node.path("pageTo").isIntegralNumber()
                && node.path("pageTo").canConvertToInt() && node.path("pageTo").intValue() >= node.path("pageFrom").intValue(), key + ".pageTo");
        if (node.has("evidenceAssetId")) id(node.path("evidenceAssetId"), false, key + ".evidenceAssetId");
        BigDecimal total = node.hasNonNull("score") ? score(node.path("score"), key + ".score") : null;
        if (!node.has("partScores")) return;
        require(node.path("partScores").isArray(), key + ".partScores");
        Set<String> seen = new HashSet<>();
        BigDecimal sum = BigDecimal.ZERO;
        for (JsonNode part : node.path("partScores")) {
            fields(part, key + ".partScores", "partKey score");
            String partKey = text(part.path("partKey"), 64, key + ".partScores.partKey");
            require(seen.add(partKey) && (!checkParts || parts.contains(partKey)), key + ".partScores.partKey 不存在或重复 " + partKey);
            sum = sum.add(score(part.path("score"), key + ".partScores." + partKey + ".score"));
        }
        if (total != null) require(sum.compareTo(total) <= 0 &&
                (!checkParts || parts.isEmpty() || seen.size() != parts.size() || sum.compareTo(total) == 0),
                key + ".partScores 合计与原卷总分不符");
    }

    static void figures(JsonNode item, Map<String, Long> resources, Set<String> figures, String key) {
        for (String name : List.of("stemHtml", "answerHtml", "analysisHtml", "html")) {
            for (Element image : Jsoup.parseBodyFragment(item.path(name).asString()).select("img")) {
                String alias = image.attr("src");
                require(!image.hasAttr("data-asset-id") && resources.containsKey(alias), key + "." + name + " 未登记题图 " + alias);
                figures.add(alias);
            }
        }
        for (String field : List.of("items", "options"))
            for (JsonNode child : item.path(field)) figures(child, resources, figures, key + "." + field);
    }

    private static boolean hasQuestionFigure(JsonNode item) {
        for (String field : List.of("stemHtml", "html")) {
            if (!Jsoup.parseBodyFragment(item.path(field).asString()).select("img,svg").isEmpty()) return true;
        }
        for (String field : List.of("items", "options")) {
            for (JsonNode child : item.path(field)) if (hasQuestionFigure(child)) return true;
        }
        return false;
    }

    private static void checkExternalLabels(String stem, JsonNode source, String key) {
        String unprefixed = stem.stripLeading();
        var explicit = java.util.regex.Pattern.compile("(?:第\\s*)?([0-9]+)(?:\\s*题|[.．、])?")
                .matcher(source.path("originalNumber").asString().strip());
        if (explicit.matches()) {
            String number = explicit.group(1);
            require(!java.util.regex.Pattern.compile("^(?:第\\s*" + number
                    + "\\s*题\\s*[:：、.．]|" + number + "\\s*[.．、](?!\\s*[0-9]))").matcher(unprefixed).find(),
                    key + ".stem 包含已登记的外层题号");
        }
        String label = source.path("sourceText").asString().strip();
        if (!label.isBlank()) {
            label = label.replaceFirst("^[【\\[（(]", "").replaceFirst("[】\\]）)]$", "").strip();
            for (String prefix : List.of("【" + label + "】", "[" + label + "]", "（" + label + "）", "(" + label + ")")) {
                require(!unprefixed.startsWith(prefix), key + ".stem 包含已登记的来源标签");
            }
        }
    }

    static String project(String html) {
        StringBuilder result = new StringBuilder();
        walk(Jsoup.parseBodyFragment(html).body(), result);
        return result.toString();
    }

    private static void walk(Node node, StringBuilder result) {
        if (node instanceof TextNode text) {
            result.append(text.getWholeText());
            return;
        }
        if (!(node instanceof Element element)) return;
        String tag = element.normalName();
        if (Set.of("img", "script", "style", "annotation", "annotation-xml").contains(tag)) return;
        if (element.hasAttr("data-latex")) {
            result.append(element.attr("data-latex"));
            return;
        }
        if ("tr".equals(tag)) {
            element.children().forEach(cell -> {
                walk(cell, result);
                result.append('|');
            });
            result.append('\n');
            return;
        }
        if ("mfrac".equals(tag) && element.childrenSize() == 2) {
            result.append('(');
            walk(element.child(0), result);
            result.append(")/(");
            walk(element.child(1), result);
            result.append(')');
            return;
        }
        if (("msup".equals(tag) || "msub".equals(tag)) && element.childrenSize() == 2) {
            walk(element.child(0), result);
            result.append("msup".equals(tag) ? "^" : "_");
            walk(element.child(1), result);
            return;
        }
        if ("sup".equals(tag) || "sub".equals(tag)) result.append("sup".equals(tag) ? "^" : "_");
        for (Node child : element.childNodes()) walk(child, result);
        if (Set.of("div", "p", "br", "li", "section").contains(tag)) result.append('\n');
    }

    static String index(String text) {
        // Canonical Unicode and ASCII width must not flatten x² into x2 or ½ into 1/2.
        StringBuilder widthFolded = new StringBuilder();
        Normalizer.normalize(text, Normalizer.Form.NFC).chars().forEach(ch ->
                widthFolded.append((char) (ch >= '！' && ch <= '～' ? ch - 0xFEE0 : ch)));
        StringBuilder index = new StringBuilder(widthFolded.length());
        int next = nextNonSpace(widthFolded, 0);
        char previous = 0;
        int groupDepth = 0;
        for (int at = next; at < widthFolded.length(); at = next) {
            char current = widthFolded.charAt(at);
            next = nextNonSpace(widthFolded, at + 1);
            char following = next < widthFolded.length() ? widthFolded.charAt(next) : 0;
            char adjacentLeft = at == 0 ? 0 : widthFolded.charAt(at - 1);
            char adjacentRight = at + 1 == widthFolded.length() ? 0 : widthFolded.charAt(at + 1);
            boolean retain = switch (current) {
                case '。', '、', '“', '”', '‘', '’' -> false;
                case ':', ',' -> termEnd(previous) && termStart(following);
                case ';' -> groupDepth > 0 && termEnd(previous) && termStart(following);
                case '.' -> Character.isDigit(adjacentRight)
                        && (!termEnd(adjacentLeft) || Character.isDigit(adjacentLeft));
                case '!' -> adjacentRight == '=' || termEnd(adjacentLeft);
                case '?' -> operator(previous) || operator(following);
                case '\'' -> termEnd(adjacentLeft) || adjacentLeft == '°' || adjacentLeft == '′';
                case '"' -> Character.isDigit(adjacentLeft) || adjacentLeft == '°' || adjacentLeft == '″';
                default -> true;
            };
            if (retain) index.append(current);
            if ("([{".indexOf(current) >= 0) groupDepth++;
            if (")]}".indexOf(current) >= 0 && groupDepth > 0) groupDepth--;
            previous = current;
        }
        return index.toString();
    }

    private static int nextNonSpace(CharSequence value, int at) {
        while (at < value.length() && (Character.isWhitespace(value.charAt(at))
                || Character.isSpaceChar(value.charAt(at)) || value.charAt(at) == 0x85)) at++;
        return at;
    }

    private static boolean termEnd(char value) {
        return letterOrDigit(value) || ")]}⁰¹²³⁴⁵⁶⁷⁸⁹₀₁₂₃₄₅₆₇₈₉".indexOf(value) >= 0;
    }

    private static boolean termStart(char value) {
        return letterOrDigit(value) || "([{+-−".indexOf(value) >= 0;
    }

    private static boolean letterOrDigit(char value) {
        return Character.isDigit(value) || value >= 'a' && value <= 'z' || value >= 'A' && value <= 'Z';
    }

    private static boolean operator(char value) {
        return "+-−*/×÷^=<>≤≥≈".indexOf(value) >= 0;
    }

    private static String compact(String value) {
        return Normalizer.normalize(value, Normalizer.Form.NFKC).replaceAll("[\\p{Z}\\s]+", "");
    }

    static long id(JsonNode value, boolean allowZero, String path) {
        require((value.isIntegralNumber() || value.isString())
                && value.asString().matches(allowZero ? "0|[1-9][0-9]{0,18}" : "[1-9][0-9]{0,18}"), path + " 须为十进制编号");
        try {
            return Long.parseLong(value.asString());
        } catch (NumberFormatException invalid) {
            throw new ServiceException(path + " 编号超出范围", 400);
        }
    }

    static Long optionalId(JsonNode parent, String field) {
        return parent.hasNonNull(field) ? id(parent.path(field), false, field) : null;
    }

    private static BigDecimal score(JsonNode value, String path) {
        require(value.isNumber(), path + " 须为数字");
        BigDecimal number = value.decimalValue();
        require(number.signum() >= 0 && number.compareTo(MAX_SCORE) <= 0 && number.stripTrailingZeros().scale() <= 2,
                path + " 须为非负数，最多两位小数");
        return number;
    }

    private static void labels(JsonNode node, String path) {
        require(node.isArray(), path + " 须为数组");
        Set<String> seen = new HashSet<>();
        for (JsonNode value : node) require(seen.add(text(value, 2_000, path)), path + " 有重复值");
    }

    static String text(JsonNode node, int max, String path) {
        require(node.isString() && !node.asString().isBlank() && node.asString().length() <= max, path + " 缺失或超长");
        return node.asString();
    }

    private static void fields(JsonNode node, String path, String names) {
        require(node.isObject(), path + " 须为对象");
        Set<String> allowed = Set.of(names.split(" "));
        for (var property : node.properties()) require(allowed.contains(property.getKey()), path + " 未知字段 " + property.getKey());
    }

    static void require(boolean valid, String path) {
        if (!valid) throw new ServiceException(path, 400);
    }
}
