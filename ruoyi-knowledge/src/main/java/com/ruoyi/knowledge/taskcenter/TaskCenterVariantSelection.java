package com.ruoyi.knowledge.taskcenter;

import com.ruoyi.common.utils.SecurityUtils;
import com.ruoyi.knowledge.domain.KbQuestion;
import com.ruoyi.knowledge.review.KbReviewService;
import com.ruoyi.knowledge.service.IKbQuestionService;
import com.ruoyi.knowledge.service.IKbSourceService;
import java.util.HashSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.stereotype.Service;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.check;

/** Verify the operator's exact, ordered mother questions at explicit publication. */
@Service
public class TaskCenterVariantSelection {
    static final String KEY = "approvedVariantSelection";
    private static final Set<String> FIELDS = Set.of("questionId", "rowVersion", "stemHash", "contentHash", "occurrenceId");
    private final IKbQuestionService questions;
    private final IKbSourceService sources;
    private final KbReviewService reviews;

    public TaskCenterVariantSelection(IKbQuestionService questions, IKbSourceService sources, KbReviewService reviews) {
        this.questions = questions;
        this.sources = sources;
        this.reviews = reviews;
    }

    private record Selection(String questionId, String rowVersion, String stemHash, String contentHash, String occurrenceId) { }

    static boolean present(TaskCenterModels.Spec spec) {
        return !selection(spec).isEmpty();
    }

    private static List<Selection> selection(TaskCenterModels.Spec spec) {
        Object value = spec.raw().get(KEY);
        if (value == null) { return List.of(); }
        check("VARIANT".equals(spec.taskType()) && value instanceof List<?>, "母题选择仅用于举一反三", 400);
        var rows = (List<?>) value;
        check(!rows.isEmpty() && rows.size() <= 12, "请选择 1 到 12 道母题", 400);
        var unique = new HashSet<String>();
        var result = new ArrayList<Selection>(rows.size());
        for (Object row : rows) {
            // The API's Jackson boundary creates a LinkedHashMap for nested
            // objects in the untyped spec; other callers use Fastjson JSONObject.
            check(row instanceof Map<?, ?>, "母题选择格式无效", 400);
            var map = (Map<?, ?>) row;
            check(map.keySet().equals(FIELDS) && decimal(map.get("questionId")) && decimal(map.get("rowVersion"))
                    && decimal(map.get("occurrenceId")) && sha(map.get("stemHash")) && sha(map.get("contentHash"))
                    && unique.add((String) map.get("questionId")), "母题版本、来源或顺序无法核对", 400);
            result.add(new Selection((String) map.get("questionId"), (String) map.get("rowVersion"),
                    (String) map.get("stemHash"), (String) map.get("contentHash"), (String) map.get("occurrenceId")));
        }
        return List.copyOf(result);
    }

    private static boolean decimal(Object raw) {
        if (!(raw instanceof String value) || !value.matches("[1-9][0-9]{0,18}")) { return false; }
        try { Long.parseLong(value); return true; }
        catch (NumberFormatException ignored) { return false; }
    }

    private static boolean sha(Object raw) {
        return raw instanceof String value && value.matches("[a-f0-9]{64}");
    }

    void verify(TaskCenterModels.Spec spec) {
        var rows = selection(spec);
        check(!rows.isEmpty(), "请核对本次使用的已批准母题和来源", 400);
        check(SecurityUtils.hasPermi("knowledge:question:query") && SecurityUtils.hasPermi("knowledge:asset:download"),
                "没有母题和来源读取权限", 403);
        var ids = rows.stream().map(row -> Long.valueOf(row.questionId())).toList();
        var byId = questions.getMany(ids).stream().collect(java.util.stream.Collectors.toMap(KbQuestion::getId, q -> q));
        check(byId.size() == ids.size(), "存在不可用的母题", 409);
        for (var row : rows) {
            var id = Long.valueOf(row.questionId());
            var q = byId.get(id);
            String rowVersion = row.rowVersion();
            String stemHash = row.stemHash();
            String contentHash = row.contentHash();
            var ready = reviews.readiness(id);
            var approval = ready.approvalReceipt();
            check(Objects.equals(q.getSubject(), spec.parameters().getString("subject"))
                    && rowVersion.equals(String.valueOf(q.getRowVersion())) && stemHash.equals(q.getStemHash())
                    && "READY".equals(ready.status()) && ready.eligible() && rowVersion.equals(ready.rowVersion())
                    && contentHash.equals(ready.contentHash()) && contentHash.equals(ready.approvalBasisHash())
                    && approval != null && KbReviewService.isApprovalAction(approval.action())
                    && "CONFIRMED".equals(approval.outcome())
                    && "READY".equals(approval.currentStatus()) && rowVersion.equals(approval.currentRowVersion()),
                    "母题内容、版本或正式资格已变化，请重新核对", 409);
            check(sources.occurrences(id, null).stream().anyMatch(occurrence ->
                    Long.valueOf(row.occurrenceId()).equals(occurrence.getId()) && "VERIFIED".equals(occurrence.getMatchStatus())
                    && stemHash.equals(occurrence.getMatchedStemHash())),
                    "母题所选来源未核实或已变化，请重新核对", 409);
        }
    }
}
