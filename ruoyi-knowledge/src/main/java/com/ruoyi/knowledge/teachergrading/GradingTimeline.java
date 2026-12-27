package com.ruoyi.knowledge.teachergrading;

import com.ruoyi.knowledge.teachergrading.GradingJournal.Child;
import com.ruoyi.knowledge.teachergrading.GradingJournal.Response;
import com.ruoyi.knowledge.teachergrading.GradingJournal.Write;
import com.ruoyi.knowledge.teachergrading.TeacherGradingModels.Answer;
import com.ruoyi.knowledge.teachergrading.TeacherGradingModels.Edit;
import com.ruoyi.knowledge.teachergrading.TeacherGradingModels.Item;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.stream.Collectors;

/** Resolve the latest judgement per attempt before choosing the most recent student answer. */
final class GradingTimeline {
    private record Attempt(int line, int number) {
    }

    private final Map<Long, Item> byId = new HashMap<>();
    private final Map<Long, Integer> lines = new HashMap<>();
    private final Map<Integer, String> initialEvidence = new HashMap<>();
    private final Map<Integer, Item> current = new TreeMap<>();
    private final List<Item> history = new ArrayList<>();

    GradingTimeline(List<Response> responses, List<Child> children) {
        var attempts = new HashMap<Integer, Integer>();
        var revisions = new HashMap<Attempt, Integer>();
        for (Response row : responses) {
            if (row.attempt() == 1 && row.revision() == 1) {
                initialEvidence.put(row.line(), row.evidence());
            }
            attempts.merge(row.line(), row.attempt(), Math::max);
            revisions.merge(new Attempt(row.line(), row.attempt()), row.revision(), Math::max);
        }
        var nested = children.stream().collect(Collectors.groupingBy(Child::parentId));
        for (Response row : responses) {
            boolean latest = row.revision() == revisions.get(new Attempt(row.line(), row.attempt()));
            boolean active = latest && row.attempt() == attempts.get(row.line());
            var values = nested.getOrDefault(row.id(), List.of());
            var item = new Item(Long.toString(row.id()), row.version(), row.attempt(), row.revision(), active, latest,
                    row.action(), row.submittedAt(), row.positionKey(), row.unitKey(), row.questionId(),
                    row.questionRowVersion(), row.bindingState(), row.captureState(),
                    values(values, "ANSWER_VALUE").stream().findFirst().orElse(null),
                    values(values, "SELECTED_OPTION"), row.judgement(), row.earnedScore(), row.maxScore(),
                    values(values, "ERROR_REASON"), row.supersedesId(), row.correctionOfId(), row.reviewedAt());
            byId.put(row.id(), item);
            lines.put(row.id(), row.line());
            history.add(item);
            if (active) {
                current.put(row.line(), item);
            }
        }
    }

    private static List<String> values(List<Child> children, String kind) {
        return children.stream().filter(child -> kind.equals(child.kind())).map(Child::value).toList();
    }

    List<Item> current() {
        return List.copyOf(current.values());
    }

    List<Item> history() {
        return List.copyOf(history);
    }

    List<Write> revise(Edit edit) {
        boolean correction = "CORRECTION".equals(edit.action());
        var changed = new ArrayList<Write>();
        for (Answer answer : edit.items()) {
            long targetId = Long.parseLong(answer.targetId());
            Item old = byId.get(targetId);
            if (old == null) {
                throw GradingRules.absent();
            }
            if (!old.latestRevision() || (correction && !old.current())) {
                throw GradingRules.conflict();
            }
            if (!Objects.equals(old.questionId(), answer.questionId())
                    || !Objects.equals(old.questionRowVersion(), answer.questionRowVersion())
                    || !Objects.equals(old.positionKey(), answer.positionKey())
                    || !Objects.equals(old.unitKey(), answer.unitKey())) {
                throw GradingRules.invalid("改判或订正不能更换原答的题位或版本");
            }
            if (correction && edit.submittedAt().compareTo(old.submittedAt()) < 0) {
                throw GradingRules.invalid("订正时间不能早于原答");
            }
            if (!correction && (!Objects.equals(old.answer(), answer.answer())
                    || !Objects.equals(old.selectedOptions(), answer.selectedOptions()))) {
                throw GradingRules.invalid("改判须保留学生原答，重新作答请选择订正");
            }
            // Never use the mutable current public question or a previous answer's option verdict.
            int line = lines.get(targetId);
            String state = GradingQuestionBindings.binding(answer, initialEvidence.get(line));
            changed.add(new Write(line, correction ? old.attempt() + 1 : old.attempt(),
                    correction ? 1 : old.revision() + 1, correction ? edit.submittedAt() : old.submittedAt(),
                    correction ? null : targetId, correction ? Long.valueOf(targetId) : nullableLong(old.correctionOfId()),
                    state, null, capture(answer), answer));
        }
        return changed;
    }

    private static Long nullableLong(String value) {
        return value == null ? null : Long.valueOf(value);
    }

    static String capture(Answer row) {
        if (row.answer() != null || !row.selectedOptions().isEmpty()) {
            return "ANSWERED";
        }
        return "PENDING".equals(row.judgement()) ? "UNREADABLE" : "BLANK";
    }

    static List<Child> children(long id, Answer row) {
        var result = new ArrayList<Child>();
        if (row.answer() != null) {
            result.add(new Child(id, "ANSWER_VALUE", "answer", 1, row.answer()));
        }
        add(result, id, "SELECTED_OPTION", row.selectedOptions());
        add(result, id, "ERROR_REASON", row.errorReasons());
        return result;
    }

    private static void add(List<Child> children, long id, String kind, List<String> values) {
        int number = 0;
        for (String value : values) {
            children.add(new Child(id, kind, value, ++number, value));
        }
    }
}
