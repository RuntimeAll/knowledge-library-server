package com.ruoyi.knowledge.solution;

import com.ruoyi.common.exception.ServiceException;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 同题同版同问。ID 和行版跨端均为十进制字符串。 */
public final class SolutionContract {
    private static final Set<String> GAPS = Set.of("CONFLICT", "REASON_MISSING", "OUT_OF_SCOPE",
            "METHOD_UNPROVEN", "DEPENDENCY_BLOCKED", "EVIDENCE_MISSING");

    private SolutionContract() { }

    public record Actor(long id, String name, boolean edit, boolean approve, boolean admin) { }

    public record Pin(String questionId, String rowVersion, String contentRevisionId, String contentHash,
                      String partKey, List<String> requiresPartKeys) {
        public void validate(long id) {
            valid(number(questionId) == id && version(rowVersion) >= 0 && number(contentRevisionId) > 0);
            valid(contentHash != null && contentHash.matches("[a-f0-9]{64}"));
            valid(partKey != null && (partKey.isEmpty() || key(partKey)));
            valid(requiresPartKeys != null && requiresPartKeys.size() <= 64);
            valid(!partKey.isEmpty() || requiresPartKeys.isEmpty());
            var seen = new HashSet<String>();
            seen.add(partKey);
            for (String part : requiresPartKeys) { valid(key(part) && seen.add(part)); }
        }

        Map<String, Object> asRequest() {
            return Map.of("questionId", questionId, "rowVersion", rowVersion, "contentRevisionId", contentRevisionId,
                    "contentHash", contentHash, "partKey", partKey, "requiresPartKeys", requiresPartKeys);
        }
    }

    public record Step(String key, String text) { }
    public record Link(String methodId, Integer definitionVersion, String role, String stepRef) { }
    public record Method(int seq, String methodId, int definitionVersion, String name, String role, String stepRef) {
        Link link() { return new Link(methodId, definitionVersion, role, stepRef); }
    }

    public record Save(Pin pin, String solutionKey, Integer expectedSolutionVersion, List<Step> steps,
                       String conclusion, String evidenceRef, List<Link> methods, List<String> gaps) {
        void validate(long question) {
            valid(pin != null && key(solutionKey) && expectedSolutionVersion != null
                    && expectedSolutionVersion >= 0 && expectedSolutionVersion < Integer.MAX_VALUE);
            pin.validate(question);
            valid(text(conclusion, 4000) && reference(evidenceRef));
            valid(steps != null && !steps.isEmpty() && steps.size() <= 64);
            Set<String> keys = new HashSet<>();
            for (Step step : steps) {
                valid(step != null && key(step.key()) && keys.add(step.key()) && text(step.text(), 4000));
            }
            valid(methods != null && methods.size() <= 32);
            Set<String> bindings = new HashSet<>();
            for (Link link : methods) {
                valid(link != null && number(link.methodId()) > 0 && link.definitionVersion() != null
                        && link.definitionVersion() > 0 && keys.contains(link.stepRef()));
                valid(("MAIN".equals(link.role()) || "AUX".equals(link.role()))
                        && bindings.add(link.methodId() + "/" + link.stepRef()));
            }
            valid(gaps != null && gaps.size() == new HashSet<>(gaps).size());
            for (String gap : gaps) { valid(gap != null && GAPS.contains(gap)); }
        }
    }

    public record Review(Pin pin, String solutionKey, Integer expectedSolutionVersion, String decision,
                         String reviewRef) {
        void validate(long question) {
            valid(pin != null && key(solutionKey) && expectedSolutionVersion != null && expectedSolutionVersion > 0);
            pin.validate(question);
            valid(decision != null && Set.of("VERIFIED", "REJECTED", "WITHDRAWN", "CONFLICT").contains(decision)
                    && reference(reviewRef));
        }
    }

    public record Solution(String solutionId, String solutionKey, int solutionVersion, String reviewStatus,
                           List<Step> steps, String conclusion, String evidenceRef, String reviewRef,
                           List<Method> methods, boolean strictEligible, List<String> gaps, boolean canReview) { }
    public record Answers(Pin pin, String status, List<String> gaps, List<Solution> solutions, boolean canEdit) { }
    public record Saved(Pin pin, String status, List<String> gaps, Solution solution, boolean reused) { }
    public record Item(String objectId, String versionId, String slotId, Integer position, String locator,
                       String viaQuestionId, String status, String reason) { }
    public record Impact(Pin pin, String status, List<String> gaps, String kind, List<Item> items,
                         int pageNum, int pageSize, boolean hasMore) { }

    static long version(String value) { return "0".equals(value) ? 0 : number(value); }

    static long number(String value) {
        valid(value != null && value.matches("[1-9][0-9]{0,18}"));
        try { return Long.parseLong(value); }
        catch (NumberFormatException e) { throw new ServiceException("编号越界", 400); }
    }

    private static boolean key(String value) {
        return value != null && value.matches("[A-Za-z0-9_.-]{1,64}");
    }

    static boolean reference(String value) {
        return text(value, 512) && !value.startsWith("/") && !value.contains("://")
                && !value.contains("\\") && !value.contains("..") && !value.contains("?")
                && value.matches("[\\p{L}0-9_.:#/@-]+");
    }

    private static boolean text(String value, int max) {
        return value != null && !value.isBlank() && value.length() <= max;
    }

    public static void valid(boolean condition) {
        if (!condition) { throw new ServiceException("请求字段、题版绑定或步骤引用无效", 400); }
    }

    static void current(boolean condition) {
        if (!condition) { throw new ServiceException("题版、小问、方法或解答状态已变化，请重新核对", 409); }
    }
}
