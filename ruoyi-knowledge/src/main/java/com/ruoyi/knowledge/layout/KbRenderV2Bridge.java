package com.ruoyi.knowledge.layout;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Maps ordered versioned slots into the shared queue and catalog structures. */
final class KbRenderV2Bridge {
    private KbRenderV2Bridge() {}

    static KbRenderRequest renderRequest(KbProductV2Preflight.Request request,
                                         KbProductV2Preflight.Prepared prepared, String key, String runId) {
        var product = prepared.snapshot();
        var nativeRequest = new KbRenderRequest();
        nativeRequest.setIdempotencyKey(key);
        nativeRequest.setTestRunId(runId);
        nativeRequest.setTemplateVersionId(prepared.version().getId());
        nativeRequest.setMaterialId(Long.valueOf(product.compositionRef().compositionId()));
        nativeRequest.setOutputRoles(request.record().outputRoles());
        nativeRequest.setOutlineScopes(request.outlineScopes());
        nativeRequest.setResourceType("EXAM".equals(product.type()) ? "EXAM_PAPER" : "WORKSHEET");
        nativeRequest.setPageNumberStyle(KbPageNumberStyle.NONE);
        nativeRequest.setParameters(new JSONObject(Map.of("title", product.title())));
        nativeRequest.setSections(sections(product));
        return nativeRequest;
    }

    private static List<KbRenderSection> sections(KbRenderV2Snapshot product) {
        var tree = JSON.parseObject(JSON.toJSONString(product.composition()));
        Map<String, JSONObject> nodes = new LinkedHashMap<>();
        for (Object node : tree.getJSONArray("nodes")) {
            var body = (JSONObject) node;
            nodes.put(body.getString("nodeId"), body);
        }
        List<KbRenderSection> sections = new ArrayList<>();
        String current = null;
        KbRenderSection section = null;
        for (var slot : product.slots()) {
            if (!slot.nodeId().equals(current)) {
                current = slot.nodeId();
                section = new KbRenderSection();
                section.setKey("section-" + (sections.size() + 1));
                section.setTitle(heading(nodes, current, product));
                section.setDayKey(dayKey(nodes, current));
                section.setQuestionRefs(new ArrayList<>());
                sections.add(section);
            }
            var reference = new KbRenderQuestionRef();
            reference.setQuestionId(Long.valueOf(slot.questionId()));
            reference.setRowVersion(Long.valueOf(slot.rowVersion()));
            section.getQuestionRefs().add(reference);
        }
        return sections;
    }

    private static String heading(Map<String, JSONObject> nodes, String id, KbRenderV2Snapshot product) {
        var treeParameters = JSON.parseObject(JSON.toJSONString(product.resolvedParameters())).getJSONObject("nodes");
        List<String> names = new ArrayList<>();
        for (var node = nodes.get(id); node != null && !"ROOT".equals(node.getString("level"));
                node = nodes.get(node.getString("parentId"))) {
            String title = node.getString("title");
            if ("DAY".equals(node.getString("level"))) {
                var fields = treeParameters.getJSONObject(node.getString("nodeId"));
                if (fields != null) {
                    String date = fields.getString("date");
                    if (date != null && !date.isBlank()) title = title + "  " + date;
                }
            }
            names.add(0, title);
        }
        var profile = JSON.parseObject(JSON.toJSONString(product.template())).getJSONObject("profile");
        String name = String.join(" / ", names.subList(0, Math.min(names.size(), profile.getIntValue("bodyDepth"))));
        if (name.length() > 300)
            throw new com.ruoyi.common.exception.ServiceException("组合层级标题过长", 400);
        return name;
    }

    private static String dayKey(Map<String, JSONObject> nodes, String id) {
        for (var node = nodes.get(id); node != null; node = nodes.get(node.getString("parentId"))) {
            if ("DAY".equals(node.getString("level"))) return "day-" + node.getIntValue("dayNumber");
        }
        return null;
    }
}
