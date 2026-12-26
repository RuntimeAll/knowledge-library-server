package com.ruoyi.knowledge.solution;

import com.alibaba.fastjson2.JSONObject;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Deterministic method attribution. The caller verifies the subject, hash, approval,
 * part key and both computations. These rules never approve a question or infer its grade.
 */
public final class TeachingRules {
    public record Decision(String code, String name, String applies, String reasoning, String boundary, String stepRef) { }

    record Work(String method, List<String> steps, String answer, String unit) {
        String text() { return String.join("。", steps); }
    }

    private static final Set<String> ACCEPTABLE = Set.of("VERIFIED", "NEEDS_REVIEW");

    private TeachingRules() { }

    /** Only for a READY question with authenticated solution receipt and resolved comparison. */
    public static Decision decide(String stem, JSONObject part) {
        return evaluate(stem, part, false);
    }

    /** A draft needs its own numerical proof. It can never activate a general attribution rule. */
    public static Decision decideDraft(String stem, JSONObject part) {
        return evaluate(stem, part, true);
    }

    private static Decision evaluate(String stem, JSONObject part, boolean draft) {
        if (part == null || stem == null || stem.isBlank() || stem.length() > 65536
                || !(part.get("verification") instanceof JSONObject verification)) { return null; }
        Work first = read(part, draft);
        Work second = read(verification, draft);
        if (first == null || second == null) { return null; }
        String source = norm(stem);
        if (draft || source.contains("平均")) {
            Decision checked = AverageProof.check(source, first, second);
            if (draft || checked != null) { return checked; }
        }
        return ProvenMathMethod.match(source, first, second);
    }

    private static String field(JSONObject row, String key) {
        return row.get(key) instanceof String s ? norm(s) : "";
    }

    private static Work read(JSONObject row, boolean draft) {
        String status = field(row, "status");
        if (!(draft ? "VERIFIED".equals(status) : ACCEPTABLE.contains(status))
                || !field(row, "uncertainty").isEmpty() || !(row.get("steps") instanceof List<?> raw)
                || raw.isEmpty() || raw.size() > 64) { return null; }
        List<String> steps = new ArrayList<>();
        for (Object value : raw) {
            if (!(value instanceof String s) || s.isBlank() || s.length() > 4096) { return null; }
            steps.add(norm(s));
        }
        String answer = field(row, "answer");
        String method = field(row, "method");
        if (answer.isBlank() || method.isBlank() || method.length() > 160) { return null; }
        return new Work(method, List.copyOf(steps), answer, field(row, "unit"));
    }

    static String norm(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFKC)
                .replaceAll("\\s+", "").replace('−', '-').replace('﹣', '-');
    }
}
