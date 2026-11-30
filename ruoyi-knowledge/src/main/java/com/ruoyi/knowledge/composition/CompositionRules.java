package com.ruoyi.knowledge.composition;

import com.ruoyi.common.exception.ServiceException;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 校验结构和计分。题目与其他实体的引用在保存事务内核实。 */
public final class CompositionRules {
    public static final String SCHEMA = "kb-composition/v2";
    private static final String TREE = "INVALID_COMPOSITION_TREE";
    private static final String SCORE = "INVALID_SLOT_SCORE";
    private static final Set<String> TYPES = Set.of("EXAM", "WORKBOOK", "TOPIC", "DAILY_CHECKIN");
    private static final Set<String> LEVELS = Set.of(
            "ROOT", "SECTION", "CHAPTER", "SUBSECTION", "KNOWLEDGE_POINT", "TOPIC", "DAY", "GROUP");

    private CompositionRules() {}

    public record Score(String partKey, BigDecimal value) {}
    public record Slot(String key, String nodeId, int order, long questionId,
            BigDecimal score, List<Score> partScores) {}
    public record Node(String key, String parent, int order, Long outline, Long point) {}
    public record Structure(String title, List<Slot> slots, List<Node> nodes) {}

    public static Structure validate(Map<String, Object> body, boolean finalize) {
        String title = text(body, "title", 300, TREE);
        String type = text(body, "type", 32, TREE);
        String mode = text(body, "scoringMode", 16, SCORE);
        demand(TYPES.contains(type), TREE, "组合类型无效");
        demand(Set.of("NONE", "PER_SLOT").contains(mode), SCORE, "计分方式无效");
        boolean scored = "PER_SLOT".equals(mode);
        Map<String, Node> nodes = new HashMap<>();
        Set<Integer> days = new HashSet<>();
        String root = null;
        for (Map<String, Object> raw : objects(body, "nodes", 500, TREE)) {
            fields(raw, Set.of("nodeId", "parentId", "level", "sortOrder", "title", "dayNumber",
                    "outlineNodeId", "kpId"), TREE);
            String key = text(raw, "nodeId", 128, TREE);
            String level = text(raw, "level", 32, TREE);
            text(raw, "title", 300, TREE);
            demand(LEVELS.contains(level), TREE, key + " 层级无效");
            String parent = raw.get("parentId") == null ? null : text(raw, "parentId", 128, TREE);
            if ("ROOT".equals(level)) {
                demand(root == null && parent == null, TREE, "须有唯一无父节点的 ROOT");
                root = key;
            } else {
                demand(parent != null, TREE, key + " 缺父节点");
            }
            if ("DAY".equals(level)) {
                demand("DAILY_CHECKIN".equals(type) && days.add(positiveInt(raw, "dayNumber", TREE)),
                        TREE, key + " 天号重复或场景无效");
            } else {
                demand(!raw.containsKey("dayNumber"), TREE, key + " 不是 DAY");
            }
            Node node = new Node(key, parent, positiveInt(raw, "sortOrder", TREE),
                    optionalId(raw, "outlineNodeId"), optionalId(raw, "kpId"));
            demand(nodes.putIfAbsent(key, node) == null, TREE, key + " 节点键重复");
        }
        demand(root != null, TREE, "缺少 ROOT");
        Map<String, Set<Integer>> order = new HashMap<>();
        for (Node node : nodes.values()) {
            ancestry(nodes, node.key());
            if (node.parent() != null) position(order, node.parent(), node.order());
        }
        Set<String> covered = new HashSet<>();
        List<Slot> slots = slots(body, nodes, order, covered, scored, finalize);
        checkTargets(body, finalize, scored, type, days, slots);
        if (finalize) demand(!slots.isEmpty() && covered.size() == nodes.size(), TREE, "有节点没有题位");
        return new Structure(title, slots, List.copyOf(nodes.values()));
    }

    private static List<Slot> slots(Map<String, Object> body, Map<String, Node> nodes,
            Map<String, Set<Integer>> order, Set<String> covered, boolean scored, boolean finalize) {
        Set<String> keys = new HashSet<>();
        List<Slot> result = new ArrayList<>();
        for (Map<String, Object> raw : objects(body, "slots", 500, TREE)) {
            fields(raw, Set.of("slotId", "nodeId", "seq", "questionId", "score", "partScores"), TREE);
            String key = text(raw, "slotId", 128, TREE);
            demand(keys.add(key), TREE, key + " 题位键重复");
            String nodeId = text(raw, "nodeId", 128, TREE);
            demand(nodes.containsKey(nodeId), TREE, key + " 的节点不存在");
            covered.addAll(ancestry(nodes, nodeId));
            int seq = positiveInt(raw, "seq", TREE);
            position(order, nodeId, seq);
            demand(scored || !(raw.containsKey("score") || raw.containsKey("partScores")),
                    SCORE, key + " 不计分");
            BigDecimal total = raw.containsKey("score") ? score(raw, "score") : null;
            demand(!finalize || !scored || total != null, SCORE, key + " 缺整题分值");
            List<Score> parts = new ArrayList<>();
            Set<String> partKeys = new HashSet<>();
            if (raw.containsKey("partScores")) {
                for (Map<String, Object> part : objects(raw, "partScores", 100, SCORE)) {
                    fields(part, Set.of("partKey", "score"), SCORE);
                    String partKey = text(part, "partKey", 128, SCORE);
                    demand(partKeys.add(partKey), SCORE, key + " 小问键重复 " + partKey);
                    parts.add(new Score(partKey, score(part, "score")));
                }
            }
            result.add(new Slot(key, nodeId, seq, id(raw, "questionId"), total, List.copyOf(parts)));
        }
        return List.copyOf(result);
    }

    public static List<Slot> orderedSlots(Structure structure) {
        record Child(int position, String node, Slot slot) {}
        Map<String, List<Child>> children = new HashMap<>();
        String root = null;
        for (var node : structure.nodes()) {
            children.put(node.key(), new ArrayList<>());
            if (node.parent() == null) root = node.key();
        }
        for (var node : structure.nodes()) {
            if (node.parent() != null)
                children.get(node.parent()).add(new Child(node.order(), node.key(), null));
        }
        for (var slot : structure.slots())
            children.get(slot.nodeId()).add(new Child(slot.order(), null, slot));
        var stack = new java.util.ArrayDeque<Child>();
        List<Slot> result = new ArrayList<>();
        stack.push(new Child(0, root, null));
        while (!stack.isEmpty()) {
            Child child = stack.pop();
            if (child.slot() != null) {
                result.add(child.slot());
            } else {
                children.get(child.node()).stream().sorted(Comparator.comparingInt(Child::position).reversed())
                        .forEach(stack::push);
            }
        }
        return result;
    }

    public static void validatePartScores(Slot slot, Set<String> itemKeys) {
        if (slot.partScores().isEmpty()) return;
        BigDecimal sum = BigDecimal.ZERO;
        for (Score score : slot.partScores()) {
            demand(itemKeys.contains(score.partKey()), SCORE, slot.key() + " 无小问 " + score.partKey());
            sum = sum.add(score.value());
        }
        if (slot.score() != null) {
            int comparison = sum.compareTo(slot.score());
            demand(comparison <= 0 && (slot.partScores().size() != itemKeys.size() || comparison == 0),
                    SCORE, slot.key() + " 小问合计与整题分值冲突");
        }
    }

    private static Set<String> ancestry(Map<String, Node> nodes, String start) {
        Set<String> path = new HashSet<>();
        for (String key = start; key != null; key = nodes.get(key).parent()) {
            demand(nodes.containsKey(key) && path.add(key), TREE, start + " 的父节点缺失或有环");
        }
        return path;
    }

    private static void position(Map<String, Set<Integer>> positions, String parent, int index) {
        demand(positions.computeIfAbsent(parent, key -> new HashSet<>()).add(index),
                TREE, parent + " 的排序位置重复 " + index);
    }

    private static void checkTargets(Map<String, Object> body, boolean finalize, boolean scored,
            String type, Set<Integer> days, List<Slot> slots) {
        if (!body.containsKey("requirements")) return;
        Map<String, Object> requirements = object(body.get("requirements"), "requirements", TREE);
        fields(requirements, Set.of("expectedSlotCount", "expectedDayCount", "expectedTotalScore"), TREE);
        if (requirements.containsKey("expectedSlotCount")) {
            int count = positiveInt(requirements, "expectedSlotCount", TREE);
            demand(!finalize || slots.size() == count, TREE, "题位数不符");
        }
        if (requirements.containsKey("expectedDayCount")) {
            int count = positiveInt(requirements, "expectedDayCount", TREE);
            demand("DAILY_CHECKIN".equals(type), TREE, "当前类型无天数目标");
            demand(!finalize || days.size() == count && days.stream().allMatch(day -> day <= count),
                    TREE, "打卡天数或天号不符");
        }
        if (requirements.containsKey("expectedTotalScore")) {
            demand(scored, SCORE, "不计分组合无总分目标");
            BigDecimal expected = score(requirements, "expectedTotalScore");
            if (finalize) {
                BigDecimal total = slots.stream().map(Slot::score).reduce(BigDecimal.ZERO, BigDecimal::add);
                demand(expected.compareTo(total) == 0, SCORE, "组合总分与目标不符");
            }
        }
    }

    private static BigDecimal score(Map<String, Object> raw, String key) {
        BigDecimal number = number(raw, key, SCORE);
        demand(number.signum() >= 0 && number.scale() <= 2, SCORE, key + " 超过范围或精度");
        return number;
    }

    public static String text(Map<String, Object> raw, String key, int max, String code) {
        Object value = raw.get(key);
        demand(value instanceof String s && !s.isBlank() && s.length() <= max, code, key + " 无效");
        return (String) value;
    }

    public static int positiveInt(Map<String, Object> raw, String key, String code) {
        BigDecimal value = number(raw, key, code);
        demand(value.scale() <= 0 && value.signum() > 0
                && value.compareTo(BigDecimal.valueOf(Integer.MAX_VALUE)) <= 0, code, key + " 须为正整数");
        return value.intValueExact();
    }

    public static long id(Map<String, Object> raw, String key) {
        String value = text(raw, key, 19, TREE);
        demand(value.matches("[1-9][0-9]*"), TREE, key + " 须为十进制 ID");
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            throw new ServiceException(TREE + "｜" + key + " 超过 ID 范围", 400);
        }
    }

    private static Long optionalId(Map<String, Object> raw, String key) {
        return raw.containsKey(key) ? id(raw, key) : null;
    }

    private static BigDecimal number(Map<String, Object> raw, String key, String code) {
        Object value = raw.get(key);
        demand(value instanceof Number, code, key + " 须为数值");
        return new BigDecimal(value.toString());
    }

    private static List<Map<String, Object>> objects(Map<String, Object> raw, String key, int max, String code) {
        Object value = raw.get(key);
        demand(value instanceof List<?> list && list.size() <= max, code, key + " 数组无效");
        return ((List<?>) value).stream().map(item -> object(item, key, code)).toList();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> object(Object value, String label, String code) {
        demand(value instanceof Map<?, ?>, code, label + " 须为对象");
        return (Map<String, Object>) value;
    }

    public static void fields(Map<String, Object> raw, Set<String> allowed, String code) {
        for (String key : raw.keySet()) demand(allowed.contains(key), code, "未知字段 " + key);
    }

    public static void demand(boolean condition, String code, String detail) {
        if (!condition) throw new ServiceException(code + "｜" + detail, 400);
    }
}
