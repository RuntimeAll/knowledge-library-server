package com.ruoyi.knowledge.layout;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.ruoyi.common.exception.ServiceException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.DateTimeException;
import java.util.*;

/** Validates the effective template and resolves generation parameters without changing a version. */
public final class KbTemplateV2Contract {
    public static final String SCHEMA = "kb-template/v2";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Set<String> TYPES = Set.of("STRING", "STRING_LIST", "INTEGER", "NUMBER", "BOOLEAN", "DATE");
    static final Set<String> NODE_LEVELS = Set.of("ROOT", "SECTION", "CHAPTER", "SUBSECTION",
            "KNOWLEDGE_POINT", "TOPIC", "DAY", "GROUP");

    private KbTemplateV2Contract() {}

    public static final class Definition {
        private final ObjectNode body;
        private final String definitionHash;
        private final String profileType;
        private final Map<String, Field> document;
        private final Map<String, Field> node;

        private Definition(ObjectNode body, String profileType, Map<String, Field> document, Map<String, Field> node) {
            this.body = body;
            this.profileType = profileType;
            this.document = document;
            this.node = node;
            this.definitionHash = KbLayoutProtocol.hash(sorted(body).toString().getBytes(StandardCharsets.UTF_8));
        }

        public JsonNode body() { return body.deepCopy(); }
        public String definitionHash() { return definitionHash; }
        public String profileType() { return profileType; }
    }

    record Field(String type, boolean required, JsonNode defaultValue, JsonNode constraints,
                 Set<String> levels, String deriveFrom) {}

    public static Definition parse(String json) {
        if (json == null || json.length() > 250_000) {
            throw invalid("TEMPLATE_COMPONENT_INVALID", "definition", "缺少定义或定义过长");
        }
        try {
            return validate(JSON.readTree(json));
        } catch (JsonProcessingException e) {
            throw invalid("TEMPLATE_COMPONENT_INVALID", "definition", "JSON 不合法");
        }
    }

    public static Definition validate(JsonNode input) {
        String componentError = "TEMPLATE_COMPONENT_INVALID";
        String fieldError = "TEMPLATE_FIELD_SCHEMA_INVALID";
        require(input != null && input.isObject() && SCHEMA.equals(input.path("schemaVersion").asText()),
                componentError, "schemaVersion", "应为 " + SCHEMA);
        ObjectNode body = JSON.createObjectNode();
        for (String key : List.of("schemaVersion", "profile", "fieldSchema", "components", "resources")) {
            if (input.has(key)) body.set(key, input.get(key).deepCopy());
        }
        require(body.toString().length() <= 250_000, componentError, "definition", "定义过长");
        JsonNode fields = body.path("fieldSchema");
        require(fields.isArray() && fields.size() <= 64, fieldError, "fieldSchema", "应为最多 64 项的数组");
        Map<String, Field> document = new LinkedHashMap<>();
        Map<String, Field> nodes = new LinkedHashMap<>();
        for (int i = 0; i < fields.size(); i++) {
            readField(fields.get(i), "fieldSchema[" + i + "]", document, nodes);
        }
        nodes.forEach((name, field) -> {
            if (field.deriveFrom() != null) {
                Field source = document.get(field.deriveFrom());
                require(source != null && "DATE".equals(source.type()), fieldError,
                        "fieldSchema." + name + ".derive.from", "须引用文档级 DATE 字段");
            }
        });
        String profileType = KbTemplateV2Components.validate(body, document);
        Definition definition = new Definition(body, profileType, document, nodes);
        if (input.has("definitionHash")) {
            require(definition.definitionHash().equals(input.path("definitionHash").asText()),
                    "TEMPLATE_VERSION_CONFLICT", "definitionHash", "定义摘要不匹配");
        }
        return definition;
    }

    public static Definition requirePublished(KbExperienceVersion version, Long templateId, Integer versionNo,
                                              String definitionHash, String compositionType) {
        if (version == null || !"PUBLISHED".equals(version.getStatus()) || !SCHEMA.equals(version.getSchemaVersion())
                || templateId == null || versionNo == null || definitionHash == null
                || !Objects.equals(version.getExperienceId(), templateId) || !Objects.equals(version.getVersionNo(), versionNo)) {
            throw conflict("templateRef", "须指定准确的已发布模板版本");
        }
        Definition definition = parse(version.getV2DefinitionJson());
        if (!definition.definitionHash().equals(definitionHash) || !definitionHash.equals(version.getDefinitionHash())) {
            throw conflict("definitionHash", "定义摘要不匹配");
        }
        if (!definition.profileType().equals(compositionType)) {
            throw conflict("profile.type", "模板类型与组合用途不一致");
        }
        verifyAssets(definition, version.getAssets());
        return definition;
    }

    public static void verifyAssets(Definition definition, List<KbLayoutAsset> assets) {
        Map<String, KbLayoutAsset> actual = new HashMap<>();
        KbLayoutProtocol.list(assets).forEach(asset -> actual.put(asset.getResourceKey(), asset));
        for (JsonNode resource : definition.body.path("resources")) {
            String key = resource.path("resourceKey").asText();
            KbLayoutAsset asset = actual.remove(key);
            if (asset == null || !String.valueOf(asset.getAssetId()).equals(resource.path("assetId").asText())
                    || !Objects.equals(asset.getSha256(), resource.path("sha256").asText())) {
                throw conflict("resources." + key, "模板资源编号或摘要不匹配");
            }
        }
        if (!actual.isEmpty()) {
            throw conflict("resources", "模板资源须登记到有效定义");
        }
    }

    public static JsonNode resolveParameters(Definition definition, JsonNode parameters, JsonNode compositionNodes) {
        String code = "TEMPLATE_PARAMETER_INVALID";
        ObjectNode parametersObject = objectOrEmpty(parameters, "parameters");
        parametersObject.fieldNames().forEachRemaining(key ->
                require(Set.of("document", "nodes").contains(key), code, "parameters." + key, "未知参数分组"));
        ObjectNode result = JSON.createObjectNode();
        ObjectNode document = result.putObject("document");
        var suppliedDocument = objectOrEmpty(parametersObject.get("document"), "parameters.document");
        validateSupplied(suppliedDocument, definition.document, "parameters.document", null);
        definition.document.forEach((key, field) -> putResolved(
                document, key, field, suppliedDocument.get(key), null, "parameters.document"));

        ObjectNode nodes = result.putObject("nodes");
        var suppliedNodes = objectOrEmpty(parametersObject.get("nodes"), "parameters.nodes");
        require(compositionNodes != null && compositionNodes.isArray(), code, "composition.nodes", "缺少组合节点数组");
        Set<String> known = new HashSet<>();
        for (JsonNode node : compositionNodes) {
            String id = node.path("nodeId").asText();
            String level = node.path("level").asText();
            require(!id.isBlank() && known.add(id) && NODE_LEVELS.contains(level), code,
                    "composition.nodes", "组合节点标识重复或类型无效");
            resolveNode(definition, suppliedNodes, nodes, document, node, id, level);
        }
        suppliedNodes.fieldNames().forEachRemaining(id ->
                require(known.contains(id), code, "parameters.nodes." + id, "节点不属于当前组合"));
        return result;
    }

    private static void resolveNode(Definition definition, ObjectNode suppliedNodes, ObjectNode nodes,
                                    ObjectNode document, JsonNode node, String id, String level) {
        String path = "parameters.nodes." + id;
        var supplied = objectOrEmpty(suppliedNodes.get(id), path);
        validateSupplied(supplied, definition.node, path, level);
        ObjectNode output = JSON.createObjectNode();
        definition.node.forEach((key, field) -> {
            if (applies(field, level)) {
                JsonNode explicit = supplied.get(key);
                JsonNode derived = explicit == null ? derive(field, document, node, path + "." + key) : null;
                putResolved(output, key, field, explicit, derived, path);
            }
        });
        if (!output.isEmpty()) nodes.set(id, output);
    }

    private static void readField(JsonNode raw, String path, Map<String, Field> document, Map<String, Field> nodes) {
        String error = "TEMPLATE_FIELD_SCHEMA_INVALID";
        KbTemplateV2Components.keys(raw, Set.of("key", "scope", "type", "required", "default",
                "constraints", "nodeLevels", "derive"), error, path);
        String key = raw.path("key").asText();
        String type = raw.path("type").asText();
        String scope = raw.path("scope").asText();
        require(raw.path("key").isTextual() && key.matches("[A-Za-z][A-Za-z0-9_-]{0,63}") && !"title".equals(key)
                && Set.of("DOCUMENT", "NODE").contains(scope) && TYPES.contains(type) && raw.path("required").isBoolean(),
                error, path, "字段标识、作用域、类型或必填标记无效");
        boolean node = "NODE".equals(scope);
        require(node || (!raw.has("nodeLevels") && !raw.has("derive")), error, path,
                "文档参数不能包含节点规则");
        Set<String> levels = raw.has("nodeLevels")
                ? KbTemplateV2Components.enumArray(raw.get("nodeLevels"), NODE_LEVELS, error, path + ".nodeLevels") : Set.of();
        String deriveFrom = null;
        if (raw.has("derive")) {
            JsonNode derive = raw.get("derive");
            KbTemplateV2Components.keys(derive, Set.of("kind", "from"), error, path + ".derive");
            require("DATE".equals(type) && levels.equals(Set.of("DAY")) && "DAY_DATE".equals(derive.path("kind").asText())
                    && derive.path("from").isTextual(), error, path + ".derive", "只支持 DAY 节点的 DAY_DATE 日期推导");
            deriveFrom = derive.path("from").asText();
        }
        var field = new Field(type, raw.path("required").booleanValue(), raw.get("default"), raw.get("constraints"),
                levels, deriveFrom);
        validateConstraints(field, path + ".constraints");
        if (field.defaultValue() != null) value(field, field.defaultValue(), error, path + ".default");
        require((node ? nodes : document).putIfAbsent(key, field) == null, error, path + ".key", "同作用域字段重复");
    }

    private static void validateConstraints(Field field, String path) {
        JsonNode rules = field.constraints();
        if (rules == null) return;
        String code = "TEMPLATE_FIELD_SCHEMA_INVALID";
        KbTemplateV2Components.keys(rules, Set.of("min", "max", "options"), code, path);
        for (String key : List.of("min", "max")) {
            if (rules.has(key)) {
                require(Set.of("INTEGER", "NUMBER").contains(field.type()) && typeMatches(field.type(), rules.get(key)),
                        code, path + "." + key, "上下限须匹配数值类型");
            }
        }
        if (rules.has("min") && rules.has("max")) {
            require(rules.get("min").decimalValue().compareTo(rules.get("max").decimalValue()) <= 0,
                    code, path, "下限大于上限");
        }
        if (rules.has("options")) {
            JsonNode options = rules.get("options");
            require(options.isArray() && !options.isEmpty() && options.size() <= 100, code, path, "允许值须为 1 至 100 项");
            Set<JsonNode> seen = new HashSet<>();
            for (JsonNode option : options) {
                require(seen.add(option) && typeMatches(field.type(), option) && inRange(rules, option),
                        code, path + ".options", "允许值重复、类型错误或超出范围");
            }
        }
    }

    private static void validateSupplied(ObjectNode supplied, Map<String, Field> fields, String path, String level) {
        supplied.fieldNames().forEachRemaining(key -> {
            Field field = fields.get(key);
            require(field != null && applies(field, level), "TEMPLATE_PARAMETER_INVALID",
                    path + "." + key, "参数未声明或不适用于该节点");
        });
    }

    private static boolean applies(Field field, String level) {
        return field.levels().isEmpty() || field.levels().contains(level);
    }

    private static JsonNode derive(Field field, ObjectNode document, JsonNode node, String path) {
        if (field.deriveFrom() == null || !document.has(field.deriveFrom())) return null;
        JsonNode day = node.path("dayNumber");
        require(day.isIntegralNumber() && day.canConvertToInt() && day.intValue() > 0,
                "TEMPLATE_PARAMETER_INVALID", path, "DAY 节点缺少有效日序");
        try {
            String date = LocalDate.parse(document.get(field.deriveFrom()).asText()).plusDays(day.longValue() - 1L).toString();
            return JSON.getNodeFactory().textNode(date);
        } catch (DateTimeException e) {
            throw invalid("TEMPLATE_PARAMETER_INVALID", path, "推导日期超出有效范围");
        }
    }

    private static void putResolved(ObjectNode output, String key, Field field, JsonNode explicit, JsonNode derived, String path) {
        JsonNode resolved = explicit != null ? explicit : derived != null ? derived : field.defaultValue();
        String code = "TEMPLATE_PARAMETER_INVALID";
        if (resolved == null) {
            require(!field.required(), code, path + "." + key, "缺少必填参数");
            return;
        }
        value(field, resolved, code, path + "." + key);
        output.set(key, resolved.deepCopy());
    }

    private static void value(Field field, JsonNode value, String code, String path) {
        require(typeMatches(field.type(), value), code, path, "类型应为 " + field.type());
        JsonNode rules = field.constraints();
        if (rules == null) return;
        require(inRange(rules, value), code, path, "数值超出范围");
        JsonNode options = rules.path("options");
        if (options.isArray()) {
            for (JsonNode option : options) {
                if (value.equals(option) || (value.isNumber() && option.isNumber()
                        && value.decimalValue().compareTo(option.decimalValue()) == 0)) return;
            }
            throw invalid(code, path, "当前值不在允许范围");
        }
    }

    private static boolean inRange(JsonNode rules, JsonNode value) {
        if (!value.isNumber()) return true;
        BigDecimal number = value.decimalValue();
        return (!rules.has("min") || number.compareTo(rules.get("min").decimalValue()) >= 0)
                && (!rules.has("max") || number.compareTo(rules.get("max").decimalValue()) <= 0);
    }

    private static boolean typeMatches(String type, JsonNode value) {
        return switch (type) {
            case "STRING" -> value.isTextual();
            case "STRING_LIST" -> value.isArray() && java.util.stream.StreamSupport.stream(value.spliterator(), false)
                    .allMatch(JsonNode::isTextual);
            case "INTEGER" -> value.isIntegralNumber();
            case "NUMBER" -> value.isNumber() && Double.isFinite(value.asDouble());
            case "BOOLEAN" -> value.isBoolean();
            case "DATE" -> validDate(value);
            default -> false;
        };
    }

    private static boolean validDate(JsonNode value) {
        if (!value.isTextual() || !value.asText().matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) return false;
        try {
            LocalDate.parse(value.asText());
            return true;
        } catch (DateTimeException e) {
            return false;
        }
    }

    private static ObjectNode objectOrEmpty(JsonNode value, String path) {
        if (value == null) return JSON.createObjectNode();
        require(value.isObject(), "TEMPLATE_PARAMETER_INVALID", path, "应为 JSON 对象");
        return (ObjectNode) value;
    }

    private static JsonNode sorted(JsonNode value) {
        if (value.isObject()) {
            TreeMap<String, JsonNode> properties = new TreeMap<>();
            value.fields().forEachRemaining(entry -> properties.put(entry.getKey(), entry.getValue()));
            var result = JSON.createObjectNode();
            properties.forEach((key, node) -> result.set(key, sorted(node)));
            return result;
        }
        if (value.isArray()) {
            var result = JSON.createArrayNode();
            value.forEach(node -> result.add(sorted(node)));
            return result;
        }
        return value;
    }

    static void require(boolean condition, String code, String path, String detail) {
        if (!condition) throw invalid(code, path, detail);
    }

    static ServiceException invalid(String code, String path, String detail) {
        return new ServiceException(code + " " + path + " " + detail, 400);
    }

    static ServiceException conflict(String path, String detail) {
        return new ServiceException("TEMPLATE_VERSION_CONFLICT " + path + " " + detail, 409);
    }
}
