package com.ruoyi.knowledge.search;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.dto.KbQuestionQuery;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

record FindRequest(String text, Map<String, Object> filters, Map<String, Object> anchor, int limit,
                   Map<String, String> overrides, String scope, String target) {
    private static final Set<String> INPUTS = Set.of("text","filters","anchor","limit","overrides","scopeKey","aliasTarget");
    private static final Set<String> FILTERS = Set.of("subject","outlineId","chapterNodeId","questionType","difficultyLevels",
            "knowledgePointIds","knowledgePointMatch","methodCode","methodRole","status","olympiad");
    private static final Set<String> ANCHOR = Set.of("questionId","rowVersion","contentRevisionId","partKey");

    static FindRequest parse(Map<String, Object> payload) {
        verify(payload != null && INPUTS.containsAll(payload.keySet()), "找题请求包含未知字段");
        String text = text(payload.get("text"), 360);
        var filters = object(payload, "filters", FILTERS);
        var anchor = object(payload, "anchor", ANCHOR);
        if (payload.containsKey("anchor")) {
            id(anchor.get("questionId"));
            version(anchor.get("rowVersion"));
            if (anchor.containsKey("partKey")) {
                key(anchor.get("partKey"));
                id(anchor.get("contentRevisionId"));
            } else if (anchor.containsKey("contentRevisionId")) {
                id(anchor.get("contentRevisionId"));
            }
        }
        verify("READY".equals(filters.getOrDefault("status","READY")), "仅查可用题");
        verify(!filters.containsKey("olympiad") || filters.get("olympiad") instanceof Boolean,
                "奥数跨年级标记应为布尔值");
        verify(!filters.containsKey("knowledgePointMatch") || filters.containsKey("knowledgePointIds"),"请指定考点");
        verify(Set.of("ANY","ALL").contains(filters.getOrDefault("knowledgePointMatch","ALL")), "考点匹配无效");
        verify(!filters.containsKey("methodRole") || filters.containsKey("methodCode")
                && Set.of("MAIN","AUX").contains(filters.get("methodRole")), "请明确方法码及角色");
        var changes = new LinkedHashMap<String,String>();
        object(payload,"overrides",null).forEach((k,v)->{
            verify(Set.of("must","prefer","exclude","off").contains(v),"条件修改无效");
            changes.put(k, (String)v);
        });
        int limit = payload.containsKey("limit") ? count(payload.get("limit")) : FindIntent.quantity(text);
        return new FindRequest(text, filters, anchor, limit, changes, optional(payload,"scopeKey",160),
                optional(payload,"aliasTarget",64));
    }

    String subject() { return optional(filters,"subject",40); }
    String method() {
        String value=optional(filters,"methodCode",64);
        verify(value==null || value.matches("[A-Z][A-Z0-9_]{0,63}"),"方法码无效");
        return value;
    }
    List<Long> points() { return values("knowledgePointIds",8).stream().map(FindRequest::id).toList(); }
    List<Integer> levels() {
        return values("difficultyLevels",5).stream().map(value -> {
            int n = count(value);
            verify(n <= 5,"难度只接受 1 至 5 档");
            return n;
        }).toList();
    }

    MethodScope methodScope(FindIntent plan) {
        if (Boolean.TRUE.equals(filters.get("olympiad"))
                || !filters.containsKey("outlineId") && !filters.containsKey("chapterNodeId")
                || plan.conditions().stream().noneMatch(c -> !"off".equals(c.mode()) && FindIntent.reasoning(c))) {
            return null;
        }
        var options = new LinkedHashMap<String,String>();
        options.put("scope", "LEARNED");
        for (String name : List.of("outlineId", "chapterNodeId")) {
            if (filters.containsKey(name)) { options.put(name, String.valueOf(filters.get(name))); }
        }
        if (plan.grade() != null) { options.put("grade", plan.grade()); }
        return MethodScope.parse(options);
    }

    KbQuestionQuery query(String subject) {
        var query = new KbQuestionQuery();
        query.setPurpose("NORMAL");
        query.setStatus("READY");
        query.setSubject(subject);
        query.setQuestionType(optional(filters,"questionType",40));
        if (filters.containsKey("outlineId")) { query.setOutlineId(id(filters.get("outlineId"))); }
        if (filters.containsKey("chapterNodeId")) { query.setOutlineNodeId(id(filters.get("chapterNodeId"))); }
        return query;
    }

    private List<?> values(String name, int maximum) {
        if (!filters.containsKey(name)) { return List.of(); }
        verify(filters.get(name) instanceof List<?>, "需要列表 "+name);
        var items = (List<?>)filters.get(name);
        verify(!items.isEmpty() && items.size()<=maximum && items.stream().noneMatch(java.util.Objects::isNull)
                && new HashSet<>(items).size()==items.size(), "列表为空、重复或超过范围 "+name);
        return items;
    }

    static void verify(boolean valid, String error) {
        if (!valid) { throw new ServiceException(error,400); }
    }
    static String text(Object raw, int limit) {
        verify(raw instanceof String s && !s.isBlank() && s.length()<=limit
                && s.chars().noneMatch(Character::isISOControl), "请核对输入内容和长度");
        return ((String)raw).strip();
    }
    static String optional(Map<String,Object> obj, String name, int limit) {
        return obj.containsKey(name) ? text(obj.get(name),limit) : null;
    }
    static String key(Object value) {
        String k = text(value,64);
        verify(k.matches("[a-zA-Z0-9_.-]+"),"小问键无效");
        return k;
    }
    static long id(Object value) {
        long id = version(value);
        verify(id>0,"编号无效");
        return id;
    }
    static long version(Object value) {
        String raw = String.valueOf(value);
        verify(raw.matches("0|[1-9][0-9]{0,18}"),"编号或版本无效");
        try { return Long.parseLong(raw); }
        catch (NumberFormatException e) { throw new ServiceException("编号或版本越界",400); }
    }
    static int count(Object value) {
        verify(value instanceof Integer n && n>=1 && n<=30,"数量应在 1 到 30 之间");
        return (int)value;
    }
    private static Map<String,Object> object(Map<String,Object> obj, String name, Set<String> known) {
        Object value = obj.getOrDefault(name, Map.of());
        verify(value instanceof Map<?,?> map && map.size()<=24, name+" 应为有效对象");
        Map<String,Object> fields = new LinkedHashMap<>();
        ((Map<?,?>)value).forEach((k,v)->{
            verify(k instanceof String && (known==null || known.contains(k)) && v!=null, "不支持的字段 "+name);
            fields.put((String)k,v);
        });
        return fields;
    }
}
