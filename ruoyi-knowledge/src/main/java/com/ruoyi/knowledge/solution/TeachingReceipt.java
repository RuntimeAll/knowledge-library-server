package com.ruoyi.knowledge.solution;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.search.TeachingProjection.Part;
import com.ruoyi.knowledge.solution.SolutionContract.Pin;
import com.ruoyi.knowledge.solution.SolutionContract.Step;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;
import static com.ruoyi.knowledge.solution.SolutionContract.current;
import static com.ruoyi.knowledge.solution.SolutionContract.valid;

/** Reuse the exact receipt, including serialisation. Independent comparison can veto, never grant authority. */
public final class TeachingReceipt {
    private static final Set<String> REVIEWABLE = Set.of("VERIFIED", "NEEDS_REVIEW");
    private static final int MAX_BYTES = 1_048_576;
    private static final JsonMapper STRICT = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    private TeachingReceipt() {}

    public record Request(String questionId, String rowVersion, String contentRevisionId, String contentHash,
                          String solutionJson, String comparisonJson, boolean preview) {
        Pin pin(String part, List<String> requires) {
            var value = new Pin(questionId, rowVersion, contentRevisionId, contentHash, part, requires);
            value.validate(SolutionContract.number(questionId));
            return value;
        }
    }

    public record Item(String partKey, String status, String methodCode, String stepRef, String solutionId,
                       boolean reused, String reason) {}

    public record Receipt(String questionId, String rowVersion, String contentRevisionId, String contentHash,
                          String status, List<Item> items) {}

    record Input(Pin pin, String stem, JSONObject first, List<Step> steps, String conclusion) {}
    record Source(JSONObject row, String digest, String comparisonDigest, Set<String> compared) {}

    static Source parse(Request request, boolean ready, byte[] raw, String previousVersion, String subject) {
        JSONObject row = object(raw);
        Set<String> compared = Set.of();
        String comparison = "";
        if (ready) {
            var questions = array(row, "questions");
            valid("question-solution/v1".equals(row.get("schemaVersion")) && questions.size() == 1);
            row = objectAt(questions, 0);
            current(request.questionId().equals(row.getString("questionId"))
                    && request.contentRevisionId().equals(row.getString("contentRevisionId"))
                    && request.contentHash().equals(row.get("contentHash"))
                    && previousVersion.equals(row.getString("rowVersion")));
            current(REVIEWABLE.contains(row.getString("status", ""))
                    && REVIEWABLE.contains(row.getString("answerStatus", "")));
            byte[] bytes = decode(request.comparisonJson());
            comparison = digest(bytes);
            compared = compare(object(bytes), array(row, "partKeys"));
        } else {
            valid("".equals(request.comparisonJson()) && "VERIFIED".equals(row.get("status"))
                    && "VERIFIED".equals(row.get("answerStatus")) && !row.containsKey("questionId"));
        }
        valid(array(row, "errors").isEmpty() && row.get("metadata") instanceof JSONObject meta
                && subject.equals(meta.get("subject")) && "EXERCISE".equals(meta.get("contentKind")));
        return new Source(row, digest(raw), comparison, compared);
    }

    static List<Input> inputs(Source source, Request request, List<Part> parts) {
        JSONArray raw = array(source.row(), "parts");
        JSONArray keys = array(source.row(), "partKeys");
        boolean single = parts.size() == 1 && parts.get(0).key().isEmpty();
        current(!parts.isEmpty() && parts.size() <= 64 && raw.size() == parts.size() && keys.size() == parts.size()
                && (single ? "SINGLE" : "GROUP").equals(source.row().getJSONObject("metadata").get("unitKind")));
        List<Input> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < parts.size(); i++) {
            Part part = parts.get(i);
            String key = single ? "root" : part.key();
            JSONObject p = objectAt(raw, i);
            current(seen.containsAll(part.requires()) && seen.add(part.key())
                    && key.equals(keys.get(i)) && key.equals(p.get("key")));
            valid(p.get("verification") instanceof JSONObject);
            JSONObject second = p.getJSONObject("verification");
            List<Step> steps = steps(p);
            steps(second);
            if (source.compared().contains(key)) {
                current(REVIEWABLE.contains(p.getString("status", ""))
                        && REVIEWABLE.contains(p.getString("answerStatus", ""))
                        && REVIEWABLE.contains(second.getString("status", "")));
            } else {
                current("VERIFIED".equals(p.get("status")) && "VERIFIED".equals(p.get("answerStatus"))
                        && "VERIFIED".equals(second.get("status")));
            }
            result.add(new Input(request.pin(part.key(), part.requires()), part.stem(), p, steps,
                    p.getString("answer") + p.getString("unit")));
        }
        return List.copyOf(result);
    }

    private static List<Step> steps(JSONObject part) {
        valid(part.get("method") instanceof String method && !method.isBlank()
                && part.get("answer") instanceof String answer && !answer.isBlank()
                && part.get("unit") instanceof String
                && part.get("uncertainty") instanceof String doubt && doubt.isBlank());
        JSONArray raw = array(part, "steps");
        valid(!raw.isEmpty() && raw.size() <= 64);
        List<Step> result = new ArrayList<>();
        for (int i = 0; i < raw.size(); i++) {
            valid(raw.get(i) instanceof String text && !text.isBlank());
            String value = (i == 0 ? part.getString("method") + "。" : "") + raw.getString(i);
            valid(value.length() <= 4000);
            result.add(new Step("s" + (i + 1), value));
        }
        return List.copyOf(result);
    }

    private static Set<String> compare(JSONObject proof, JSONArray keys) {
        current(keys.equals(array(proof, "partKeys")) && !keys.isEmpty() && keys.size() <= 64);
        if ("DETERMINISTIC".equals(proof.get("kind"))) {
            valid(!proof.containsKey("parts"));
            return Set.of();
        }
        valid("INDEPENDENT_COMPARISON".equals(proof.get("kind")));
        JSONArray results = array(proof, "parts");
        valid(!results.isEmpty() && results.size() <= keys.size());
        Set<String> checked = new HashSet<>();
        int previous = -1;
        for (int i = 0; i < results.size(); i++) {
            var p = objectAt(results, i);
            int position = keys.indexOf(p.get("key"));
            current(position > previous && "MATCH".equals(p.get("verdict"))
                    && p.get("reason") instanceof String reason && !reason.isBlank());
            previous = position;
            checked.add(keys.getString(position));
        }
        return Set.copyOf(checked);
    }

    private static JSONArray array(JSONObject value, String key) {
        valid(value.get(key) instanceof JSONArray);
        return value.getJSONArray(key);
    }

    private static JSONObject objectAt(JSONArray array, int index) {
        valid(array.get(index) instanceof JSONObject);
        return array.getJSONObject(index);
    }

    private static JSONObject object(byte[] bytes) {
        try {
            var tree = STRICT.readTree(bytes);
            valid(tree != null && tree.isObject());
            return JSON.parseObject(tree.toString());
        } catch (JacksonException | com.alibaba.fastjson2.JSONException failure) {
            throw new ServiceException("请提供单题原始 JSON 凭据", 400);
        }
    }

    static byte[] decode(String source) {
        valid(source != null && !source.isEmpty() && source.length() <= ((MAX_BYTES + 2) / 3) * 4);
        try {
            byte[] raw = Base64.getDecoder().decode(source);
            valid(raw.length <= MAX_BYTES && Base64.getEncoder().encodeToString(raw).equals(source));
            return raw;
        } catch (IllegalArgumentException invalid) {
            throw new ServiceException("原始凭据编码有误", 400);
        }
    }

    static String digest(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
