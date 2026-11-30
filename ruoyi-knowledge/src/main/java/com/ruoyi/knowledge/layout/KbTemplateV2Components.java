package com.ruoyi.knowledge.layout;

import static com.ruoyi.knowledge.layout.KbTemplateV2Contract.require;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;

/** Known component kinds and their slot, scope, position and asset rules. */
final class KbTemplateV2Components {
    private static final String CODE = "TEMPLATE_COMPONENT_INVALID";
    private static final Set<String> PAGED = Set.of("COVER", "TOC", "BODY", "ENDING");
    private static final Set<String> ANCHORED = Set.of("HEADER", "FOOTER", "PAGE_NUMBER", "WATERMARK");
    private static final Set<String> KINDS = Set.of("GLOBAL", "COVER", "TOC", "BODY", "ENDING",
            "HEADER", "FOOTER", "PAGE_NUMBER", "WATERMARK");
    private static final Set<String> CORE = Set.of("GLOBAL", "BODY", "PAGE_NUMBER");
    private static final Map<String, Set<String>> PROFILES = Map.of("EXAM", CORE, "TOPIC", CORE, "DAILY_CHECKIN", CORE,
            "WORKBOOK", Set.of("GLOBAL", "COVER", "TOC", "BODY", "PAGE_NUMBER", "ENDING"));
    private static final Set<String> ANCHORS = Set.of("TOP_LEFT", "TOP_CENTER", "TOP_RIGHT", "CENTER",
            "BOTTOM_LEFT", "BOTTOM_CENTER", "BOTTOM_RIGHT");

    private KbTemplateV2Components() {}

    static String validate(JsonNode body, Map<String, KbTemplateV2Contract.Field> document) {
        JsonNode profile = body.path("profile");
        keys(profile, Set.of("type", "bodyDepth", "requiredComponents", "tocRule"), CODE, "profile");
        String type = profile.path("type").asText();
        require(PROFILES.containsKey(type), CODE, "profile.type", "未登记此模板类型");
        positive(profile.path("bodyDepth"), "profile.bodyDepth");
        if ("WORKBOOK".equals(type)) {
            JsonNode tocRule = profile.path("tocRule");
            require(tocRule.isObject() && !tocRule.isEmpty(), CODE, "profile.tocRule", "教辅须声明目录规则");
        }
        Set<String> mandatory = enumArray(profile.path("requiredComponents"), KINDS, CODE, "profile.requiredComponents");
        require(mandatory.containsAll(PROFILES.get(type)), CODE, "profile.requiredComponents", "未声明该类型的必需部件");

        JsonNode components = body.path("components");
        require(components.isArray() && components.size() <= KINDS.size(), CODE, "components", "部件列表无效");
        Set<String> knownResources = resources(body.get("resources"));
        Set<String> seen = new HashSet<>();
        Set<String> active = new HashSet<>();
        Set<Integer> orders = new HashSet<>();
        for (int i = 0; i < components.size(); i++) {
            JsonNode component = components.get(i);
            String path = "components[" + i + "]";
            keys(component, Set.of("kind", "enabled", "config", "order", "scope"), CODE, path);
            String kind = component.path("kind").asText();
            require(KINDS.contains(kind) && seen.add(kind) && component.path("enabled").isBoolean()
                    && component.path("config").isObject(), CODE, path, "部件类型、启用状态或配置无效");
            validatePlacement(component, path, kind, orders);
            JsonNode config = component.path("config");
            reference(config, kind, "", document, knownResources, path + ".config");
            if (component.path("enabled").booleanValue()) {
                validateConfig(kind, config, path + ".config");
                active.add(kind);
            }
        }
        require(active.containsAll(mandatory), CODE, "components", "有必需部件缺失或未启用");
        return type;
    }

    private static void validatePlacement(JsonNode component, String path, String kind, Set<Integer> orders) {
        boolean enabled = component.path("enabled").booleanValue();
        require(!component.has("scope") || ANCHORED.contains(kind), CODE, path + ".scope", "此部件不接受定位作用域");
        require(!component.has("order") || PAGED.contains(kind), CODE, path + ".order", "此部件不接受页序");
        if (component.has("order") || (enabled && PAGED.contains(kind))) {
            JsonNode order = component.path("order");
            positive(order, path + ".order");
            if (enabled) require(orders.add(order.intValue()), CODE, path + ".order", "启用部件的页序重复");
        }
        if (component.has("scope") || (enabled && ANCHORED.contains(kind))) {
            require(Set.of("ALL", "BODY_ONLY", "FIRST_PAGE").contains(component.path("scope").asText()),
                    CODE, path + ".scope", "位置作用域无效");
        }
    }

    private static void validateConfig(String kind, JsonNode config, String path) {
        switch (kind) {
            case "GLOBAL" -> global(config, path);
            case "BODY" -> require("sections".equals(config.path("slot").asText()), CODE, path + ".slot", "正文只接受 sections 槽位");
            case "HEADER", "FOOTER", "PAGE_NUMBER", "WATERMARK" -> anchored(kind, config, path);
            default -> { /* These page components have no mandatory payload beyond their validated config object. */ }
        }
    }

    private static void global(JsonNode config, String path) {
        JsonNode page = config.path("page");
        require(page.isObject() && Set.of("A3", "A4", "A5", "LETTER").contains(page.path("paper").asText())
                && Set.of("PORTRAIT", "LANDSCAPE").contains(page.path("orientation").asText()),
                CODE, path + ".page", "纸型或方向无效");
        JsonNode margins = page.path("marginMm");
        Set<String> sides = Set.of("top", "right", "bottom", "left");
        keys(margins, sides, CODE, path + ".page.marginMm");
        for (String side : sides) number(margins.path(side), 0, 100, path + ".page.marginMm." + side);
        JsonNode title = config.path("title");
        require(title.isObject() && "CENTER".equals(title.path("align").asText()) && !title.has("text"),
                CODE, path + ".title", "主标题取成品标题并居中");
        if (title.has("fontSizePt")) number(title.get("fontSizePt"), 1, 120, path + ".title.fontSizePt");
        JsonNode pagination = config.get("pagination");
        if (pagination != null) {
            keys(pagination, Set.of("longQuestion", "blankSpace", "minQuestionGapMm"), CODE, path + ".pagination");
            if (pagination.has("longQuestion")) {
                require(Set.of("SPLIT_AT_SAFE_BOUNDARY", "KEEP_TOGETHER").contains(pagination.path("longQuestion").asText()),
                        CODE, path + ".pagination.longQuestion", "跨页处理规则无效");
            }
            if (pagination.has("blankSpace")) {
                require(Set.of("COMPACT_WITH_LIMIT", "KEEP").contains(pagination.path("blankSpace").asText()),
                        CODE, path + ".pagination.blankSpace", "布白规则无效");
            }
            if (pagination.has("minQuestionGapMm")) {
                number(pagination.get("minQuestionGapMm"), 0, 100, path + ".pagination.minQuestionGapMm");
            }
        }
    }

    private static void anchored(String kind, JsonNode config, String path) {
        require(ANCHORS.contains(config.path("anchor").asText()), CODE, path + ".anchor", "定位锚点无效");
        if (config.has("fontSizePt")) number(config.get("fontSizePt"), 1, 120, path + ".fontSizePt");
        if ("PAGE_NUMBER".equals(kind)) {
            JsonNode format = config.path("format");
            require(format.isTextual() && format.asText().length() <= 100 && format.asText().contains("{page}")
                        && !format.asText().replace("{page}", "").replace("{pages}", "").matches("(?s).*[{}].*"),
                    CODE, path + ".format", "页码格式须使用 {page}，可使用 {pages}");
            positive(config.path("startAt"), path + ".startAt");
        } else {
            require(nonblankText(config.path("text")) || config.has("resourceKey") || config.has("fieldRef"),
                    CODE, path, "定位部件需要文字、字段引用或已登记图件");
            if ("WATERMARK".equals(kind)) {
                number(config.path("opacity"), 0, 1, path + ".opacity");
            }
        }
    }

    private static Set<String> resources(JsonNode resources) {
        if (resources == null) return Set.of();
        require(resources.isArray() && resources.size() <= 64, CODE, "resources", "资源须为最多 64 项的数组");
        Set<String> keys = new HashSet<>();
        for (var resource : resources) {
            keys(resource, Set.of("resourceKey", "assetId", "sha256"), CODE, "resources");
            String key = resource.path("resourceKey").asText();
            require(resource.path("resourceKey").isTextual() && key.matches("[A-Za-z0-9][A-Za-z0-9_.:-]{0,127}")
                    && keys.add(key) && resource.path("assetId").isTextual()
                    && resource.path("assetId").asText().matches("[1-9][0-9]{0,18}")
                    && resource.path("sha256").asText().matches("[a-f0-9]{64}"), CODE, "resources", "资源标识、编号或摘要无效");
        }
        return keys;
    }

    private static void reference(JsonNode value, String kind, String position, Map<String, KbTemplateV2Contract.Field> document,
                                  Set<String> resources, String path) {
        if (value.isObject()) {
            if (value.has("resourceKey")) {
                require(resources.contains(value.path("resourceKey").asText()), CODE, path + ".resourceKey", "引用了未登记图件");
            }
            if (value.has("fieldRef")) {
                String expected = switch (kind + position) {
                    case "GLOBAL.subtitle", "HEADER", "FOOTER", "WATERMARK" -> "STRING";
                    case "BODY.studentFields" -> "STRING_LIST";
                    default -> "";
                };
                String ref = value.path("fieldRef").asText();
                var field = ref.startsWith("document.") ? document.get(ref.substring("document.".length())) : null;
                require(field != null && expected.equals(field.type()), "TEMPLATE_FIELD_SCHEMA_INVALID", path + ".fieldRef",
                        "此部件位置未登记该类型的文档字段");
            }
            value.fields().forEachRemaining(entry -> reference(entry.getValue(), kind, position + "." + entry.getKey(),
                    document, resources, path + "." + entry.getKey()));
        } else if (value.isArray()) {
            for (int i = 0; i < value.size(); i++) reference(value.get(i), kind, position + "[]", document, resources, path + "[" + i + "]");
        }
    }

    static void keys(JsonNode object, Set<String> allowed, String code, String path) {
        require(object.isObject(), code, path, "应为 JSON 对象");
        object.fieldNames().forEachRemaining(key -> require(allowed.contains(key), code, path + "." + key, "未知字段"));
    }

    static Set<String> enumArray(JsonNode value, Set<String> values, String code, String path) {
        require(value.isArray() && !value.isEmpty(), code, path, "应为非空数组");
        Set<String> result = new HashSet<>();
        for (JsonNode item : value) {
            require(item.isTextual() && values.contains(item.asText()) && result.add(item.asText()), code, path, "枚举值无效或重复");
        }
        return result;
    }

    private static void positive(JsonNode value, String path) {
        require(value.isIntegralNumber() && value.canConvertToInt() && value.intValue() > 0, CODE, path, "应为正整数");
    }

    private static boolean nonblankText(JsonNode value) {
        return value.isTextual() && !value.asText().isBlank();
    }

    private static void number(JsonNode value, double min, double max, String path) {
        double number = value.asDouble();
        require(value.isNumber() && Double.isFinite(number) && number >= min && number <= max, CODE, path, "数值超出范围");
    }
}
