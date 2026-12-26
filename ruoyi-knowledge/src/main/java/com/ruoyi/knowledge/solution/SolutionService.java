package com.ruoyi.knowledge.solution;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.review.KbQualityRead;
import com.ruoyi.knowledge.search.QuestionFinder;
import com.ruoyi.knowledge.search.index.SearchIndex;
import com.ruoyi.knowledge.solution.SolutionContract.Actor;
import com.ruoyi.knowledge.solution.SolutionContract.Answers;
import com.ruoyi.knowledge.solution.SolutionContract.Pin;
import com.ruoyi.knowledge.solution.SolutionContract.Review;
import com.ruoyi.knowledge.solution.SolutionContract.Save;
import com.ruoyi.knowledge.solution.SolutionContract.Saved;
import com.ruoyi.knowledge.solution.SolutionContract.Solution;
import com.ruoyi.knowledge.solution.SolutionLedger.Entry;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import static com.ruoyi.knowledge.solution.SolutionContract.current;
import static com.ruoyi.knowledge.solution.SolutionContract.valid;

/** 解答路径独立追加。本人草稿允许留待核解答，复核仍需正式找题资格。 */
@Service
public class SolutionService {
    private final SolutionLedger ledger;
    private final QuestionFinder finder;
    private final SearchIndex index;

    public SolutionService(SolutionLedger ledger, QuestionFinder finder, SearchIndex index) {
        this.ledger = ledger;
        this.finder = finder;
        this.index = index;
    }

    private SolutionLedger.Scope checked(Pin pin, boolean lock, Actor editor) {
        var scope = ledger.scope(pin, lock);
        if ("DRAFT".equals(scope.status())) {
            current(editor != null && editor.edit() && finder.matchesOwnDraft(pin.asRequest(), editor.name()));
        } else {
            current("READY".equals(scope.status()) && finder.detail(pin.asRequest()) != null);
        }
        return scope;
    }

    @KbQualityRead
    @Transactional(readOnly = true)
    public Answers read(long id, Pin pin, Actor actor) {
        pin.validate(id);
        var scope = checked(pin, false, actor);
        String subject = scope.subject();
        var rows = ledger.latest(pin, subject);
        var paths = visible(pin, rows, actor, scope.ready());
        var gaps = new LinkedHashSet<String>();
        if (blocked(pin, rows)) { gaps.add("DEPENDENCY_BLOCKED"); }
        for (var path : paths) { gaps.addAll(path.gaps()); }
        String status = scope.ready() && gaps.isEmpty() ? (paths.isEmpty() ? "EMPTY" : "OK") : "INCOMPLETE";
        return new Answers(pin, status, List.copyOf(gaps), paths, actor.edit());
    }

    @KbQualityRead
    @Transactional(rollbackFor = Exception.class)
    public Saved save(long id, Save input, Actor actor) {
        allowed(actor.edit());
        valid(input != null);
        input.validate(id);
        Pin pin = input.pin();
        var scope = checked(pin, true, actor);
        String subject = scope.subject();
        var rows = ledger.latest(pin, subject);
        Entry last = latest(rows, pin, input.solutionKey());
        int expected = input.expectedSolutionVersion();
        if (last != null && last.version() == expected + 1) {
            current(last.repeats(input, actor));
            return response(pin, rows, actor, last.id(), true, scope.ready());
        }
        current((last == null ? 0 : last.version()) == expected);
        ledger.lockMethods(input.methods(), subject);
        long newId = ledger.insert(input, actor);
        var refreshed = ledger.latest(pin, subject);
        Entry added = latest(refreshed, pin, input.solutionKey());
        current(added != null && added.id() == newId && added.repeats(input, actor));
        return response(pin, refreshed, actor, newId, false, scope.ready());
    }

    @KbQualityRead
    @Transactional(rollbackFor = Exception.class)
    public Saved review(long id, long solutionId, Review input, Actor actor) {
        allowed(actor.approve());
        valid(solutionId > 0 && input != null);
        input.validate(id);
        Pin pin = input.pin();
        var scope = checked(pin, true, null);
        String subject = scope.subject();
        var rows = ledger.latest(pin, subject);
        Entry row = latest(rows, pin, input.solutionKey());
        current(row != null && row.id() == solutionId && row.version() == input.expectedSolutionVersion());
        allowed(!row.ownedBy(actor));
        if (input.decision().equals(row.status())) {
            current(row.stamp() != null && Long.toString(actor.id()).equals(row.stamp().actorId())
                    && input.reviewRef().equals(row.stamp().reference()));
            return response(pin, rows, actor, row.id(), true, scope.ready());
        }
        if ("WITHDRAWN".equals(input.decision())) {
            current("VERIFIED".equals(row.status()));
        } else {
            current("PENDING".equals(row.status()));
        }
        if ("VERIFIED".equals(input.decision())) {
            current(gaps(row).isEmpty() && !blocked(pin, rows) && !conflicted(pin.partKey(), rows));
            current(!input.reviewRef().equals(row.evidence().reference()));
            ledger.lockMethods(row.links(), subject);
        }
        ledger.decide(row, input, actor);
        var refreshed = ledger.latest(pin, subject);
        Entry updated = latest(refreshed, pin, input.solutionKey());
        current(updated != null && updated.id() == row.id() && input.decision().equals(updated.status()));
        return response(pin, refreshed, actor, row.id(), false, scope.ready());
    }

    private static Entry latest(List<Entry> rows, Pin pin, String key) {
        return rows.stream().filter(r -> pin.partKey().equals(r.part()) && key.equals(r.key()))
                .findFirst().orElse(null);
    }

    private Saved response(Pin pin, List<Entry> rows, Actor actor, long target, boolean reused, boolean ready) {
        var path = visible(pin, rows, actor, ready).stream().filter(p -> Long.toString(target).equals(p.solutionId()))
                .findFirst().orElseThrow(() -> new ServiceException("请重新核对解答版本", 409));
        if (!reused && ready) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    index.changed(new SearchIndex.Changed("QUESTION", Long.parseLong(pin.questionId())));
                }
            });
        }
        return new Saved(pin, path.strictEligible() ? "OK" : "INCOMPLETE", path.gaps(), path, reused);
    }

    private static boolean conflicted(String key, List<Entry> rows) {
        return rows.stream().filter(r -> r.part().equals(key)).anyMatch(r -> "CONFLICT".equals(r.status())
                || ("PENDING".equals(r.status()) && r.evidence().gaps().contains("CONFLICT")));
    }

    private static boolean blocked(Pin pin, List<Entry> rows) {
        for (String required : pin.requiresPartKeys()) {
            if (conflicted(required, rows) || rows.stream().noneMatch(r -> r.part().equals(required)
                    && "VERIFIED".equals(r.status()) && gaps(r).isEmpty())) { return true; }
        }
        return false;
    }

    private static Set<String> gaps(Entry row) {
        var gaps = new LinkedHashSet<>(row.evidence().gaps());
        if ("CONFLICT".equals(row.status())) { gaps.add("CONFLICT"); }
        if (row.evidence().reference() == null || ("VERIFIED".equals(row.status())
                && (row.stamp() == null || row.stamp().reference() == null))) { gaps.add("EVIDENCE_MISSING"); }
        if (row.methods().stream().noneMatch(m -> "MAIN".equals(m.role())) || row.methods().stream()
                .anyMatch(m -> m.name() == null || row.steps().stream().noneMatch(s -> m.stepRef().equals(s.key())))) {
            gaps.add("METHOD_UNPROVEN");
        }
        return gaps;
    }

    private static List<Solution> visible(Pin pin, List<Entry> rows, Actor actor, boolean ready) {
        boolean blocked = blocked(pin, rows);
        boolean conflict = conflicted(pin.partKey(), rows);
        return rows.stream().filter(row -> row.part().equals(pin.partKey())).map(row -> {
            var gaps = gaps(row);
            if (blocked) { gaps.add("DEPENDENCY_BLOCKED"); }
            if (conflict) { gaps.add("CONFLICT"); }
            boolean verified = ready && "VERIFIED".equals(row.status()) && gaps.isEmpty();
            boolean canReview = ready && actor.approve() && !row.ownedBy(actor)
                    && ("PENDING".equals(row.status()) || "VERIFIED".equals(row.status()));
            return new Solution(Long.toString(row.id()), row.key(), row.version(), row.status(), row.steps(),
                    row.conclusion(), row.evidence().reference(), row.stamp() == null ? null : row.stamp().reference(),
                    row.methods(), verified, List.copyOf(gaps), canReview);
        }).toList();
    }

    private static void allowed(boolean granted) {
        if (!granted) { throw new ServiceException("无权执行本次解答维护或复核", 403); }
    }
}
