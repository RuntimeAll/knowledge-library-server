package com.ruoyi.knowledge.solution;

import com.ruoyi.knowledge.review.KbQualityRead;
import com.ruoyi.knowledge.review.TeachingAuthorizations;
import com.ruoyi.knowledge.review.TeachingAuthorizations.Operator;
import com.ruoyi.knowledge.search.TeachingProjection;
import com.ruoyi.knowledge.search.index.SearchIndex;
import com.ruoyi.knowledge.solution.SolutionContract.Actor;
import com.ruoyi.knowledge.solution.SolutionContract.Link;
import com.ruoyi.knowledge.solution.SolutionContract.Pin;
import com.ruoyi.knowledge.solution.SolutionContract.Review;
import com.ruoyi.knowledge.solution.SolutionContract.Save;
import com.ruoyi.knowledge.solution.SolutionLedger.Entry;
import com.ruoyi.knowledge.solution.SolutionLedger.Scope;
import com.ruoyi.knowledge.solution.TeachingDefinitionStore.Target;
import com.ruoyi.knowledge.solution.TeachingReceipt.Input;
import com.ruoyi.knowledge.solution.TeachingReceipt.Item;
import com.ruoyi.knowledge.solution.TeachingReceipt.Receipt;
import com.ruoyi.knowledge.solution.TeachingReceipt.Request;
import com.ruoyi.knowledge.solution.TeachingReceipt.Source;
import com.ruoyi.knowledge.solution.TeachingRules.Decision;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static com.ruoyi.knowledge.solution.SolutionContract.current;
import static com.ruoyi.knowledge.solution.SolutionContract.number;
import static com.ruoyi.knowledge.solution.SolutionService.blocked;
import static com.ruoyi.knowledge.solution.SolutionService.conflicted;
import static com.ruoyi.knowledge.solution.SolutionService.gaps;
import static com.ruoyi.knowledge.solution.SolutionService.latest;

/** One question per transaction. The transport supplies evidence, never rule names, reviewer IDs or links. */
@Service
public class TeachingCollector {
    private static final String PENDING = "PENDING";
    private static final String VERIFIED = "VERIFIED";
    private static final String UNKNOWN = "METHOD_UNPROVEN";
    private final TeachingAuthorizations approvals;
    private final TeachingProjection projection;
    private final TeachingDefinitionStore definitions;
    private final SolutionLedger ledger;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate transaction;

    public TeachingCollector(TeachingAuthorizations approvals, TeachingProjection projection,
                             TeachingDefinitionStore definitions, SolutionLedger ledger,
                             ApplicationEventPublisher events, PlatformTransactionManager manager) {
        this.approvals = approvals;
        this.projection = projection;
        this.definitions = definitions;
        this.ledger = ledger;
        this.events = events;
        transaction = new TransactionTemplate(manager);
        transaction.setTimeout(12);
    }

    @KbQualityRead
    public Receipt collect(Request request) {
        Operator owner = approvals.operator();
        Pin pin = request.pin("", List.of());
        byte[] raw = TeachingReceipt.decode(request.solutionJson());
        return transaction.execute(status -> process(owner, request, pin, raw));
    }

    private Receipt process(Operator owner, Request request, Pin pin, byte[] raw) {
        var scope = ledger.scope(pin, true);
        current(scope.ready() || "DRAFT".equals(scope.status()));
        String previous = scope.ready() ? approvals.confirm(owner, number(pin.questionId()), pin.rowVersion(),
                pin.contentRevisionId(), pin.contentHash(), TeachingReceipt.digest(raw)) : "";
        var source = TeachingReceipt.parse(request, scope.ready(), raw, previous, scope.subject());
        var parts = projection.parts(pin.asRequest(), scope.ready(), owner.name());
        var inputs = TeachingReceipt.inputs(source, request, parts);
        var actor = new Actor(owner.id(), owner.name(), true, false, false);
        var context = new Context(scope, actor, source, previous, request.preview());
        var results = new ArrayList<Item>();
        var eligible = new HashSet<String>();
        for (var input : inputs) {
            Item result = handle(context, input, eligible);
            if (VERIFIED.equals(result.status())) { eligible.add(result.partKey()); }
            results.add(result);
        }
        if (scope.ready() && !request.preview() && results.stream().anyMatch(i -> !i.reused())) {
            events.publishEvent(new SearchIndex.Changed("QUESTION", number(pin.questionId())));
        }
        return new Receipt(pin.questionId(), pin.rowVersion(), pin.contentRevisionId(), pin.contentHash(),
                request.preview() ? "PREVIEW" : "READ_BACK", List.copyOf(results));
    }

    private record Context(Scope scope, Actor actor, Source source, String previous, boolean preview) {
        String subject() { return scope.subject(); }
        boolean ready() { return scope.ready(); }
        String key() { return "dual-" + source.digest().substring(0, 40); }
        String reference() { return "dual:" + source.digest() + ":"; }
        String proof(Pin pin, Decision rule) {
            return "rule-v1:" + rule.code() + ":" + pin.contentRevisionId() + ":" + pin.partKey()
                    + ":" + source.digest() + ":" + source.comparisonDigest();
        }
    }

    private Item handle(Context context, Input input, Set<String> eligible) {
        Pin pin = input.pin();
        List<Entry> rows = ledger.latest(pin, context.subject());
        Entry prior = previous(context, input, rows);
        boolean conflict = conflicted(pin.partKey(), rows);
        boolean waiting = blocked(pin, rows) && !(context.preview() && eligible.containsAll(pin.requiresPartKeys()));
        Decision rule = resolveRule(context, input, conflict || waiting);
        String proof = rule == null ? "" : context.proof(pin, rule);
        Target target = rule == null ? null : definitions.resolve(rule, context.actor().name(), proof, context.preview());
        if (!context.ready() && target != null) {
            current(prior != null && prior.evidence().reference().equals(context.reference()
                    + target.id() + ":" + target.version()));
        }
        String reason = conflict ? "CONFLICT" : waiting ? "DEPENDENCY_BLOCKED" : target == null ? UNKNOWN :
                context.ready() ? "" : "DRAFT";
        boolean verify = reason.isEmpty();
        String code = target == null ? "" : rule.code();
        String step = target == null ? "" : rule.stepRef();
        String status = verify ? VERIFIED : PENDING;
        if (context.preview()) { return new Item(pin.partKey(), status, code, step, "", false, reason); }
        if (target != null && input.first().getString("method")
                .equals(input.first().getJSONObject("verification").getString("method"))) {
            definitions.aliases(rule, target, input.first().getString("method"), context.actor().name(), proof);
        }
        if (target == null && !context.ready()) {
            current(prior != null && prior.methods().isEmpty());
            return new Item(pin.partKey(), PENDING, "", "", Long.toString(prior.id()), true, reason);
        }
        var save = save(context, input, prior, target, step);
        Entry stored = persist(context, save, prior);
        boolean reused = stored == prior;
        if (verify && PENDING.equals(stored.status())) {
            stored = certify(context, save, stored, proof);
            reused = false;
        }
        current(status.equals(stored.status()) && stored.repeats(save, context.actor()));
        if (verify) {
            current(gaps(stored).isEmpty() && proof.equals(stored.stamp().reference())
                    && TeachingDefinitionStore.SYSTEM.equals(stored.stamp().actorId()));
        }
        return new Item(pin.partKey(), status, code, step, Long.toString(stored.id()), reused, reason);
    }

    private static Decision resolveRule(Context context, Input input, boolean blocked) {
        if (blocked || !"MATH".equals(context.subject())) { return null; }
        return context.ready() ? TeachingRules.decide(input.stem(), input.first())
                : TeachingRules.decideDraft(input.stem(), input.first());
    }

    private static Entry previous(Context context, Input input, List<Entry> rows) {
        Pin pin = input.pin();
        Entry row = latest(rows, pin, context.key());
        if (row == null && context.ready()) {
            // A previously upgraded path keeps the original draft key.
            var upgraded = rows.stream().filter(e -> e.part().equals(pin.partKey())
                    && e.key().matches("dual-[a-f0-9]{40}") && e.evidence().reference() != null
                    && e.evidence().reference().startsWith(context.reference())).toList();
            current(upgraded.size() <= 1);
            if (!upgraded.isEmpty()) { row = upgraded.get(0); }
        }
        if (row == null && context.ready()) {
            // An approved draft has a new row version and a new file digest. Continue only its exact own path.
            var before = new Pin(pin.questionId(), context.previous(), pin.contentRevisionId(), pin.contentHash(),
                    pin.partKey(), pin.requiresPartKeys());
            var same = rows.stream().filter(e -> sameContent(context.actor(), input, e)
                    && before.equals(e.evidence().pin()) && dualPath(e)).toList();
            current(same.size() <= 1 && same.stream().allMatch(e -> PENDING.equals(e.status()) && e.stamp() == null));
            return same.isEmpty() ? null : same.get(0);
        }
        current(row != null && sameContent(context.actor(), input, row) && pin.equals(row.evidence().pin())
                && row.evidence().reference() != null && row.evidence().reference().startsWith(context.reference())
                && (PENDING.equals(row.status()) && row.stamp() == null
                || context.ready() && VERIFIED.equals(row.status()) && row.stamp() != null));
        return row;
    }

    private static boolean dualPath(Entry entry) {
        String reference = entry.evidence().reference();
        return reference != null && reference.matches("dual:[a-f0-9]{64}:(none:0|[1-9][0-9]*:[1-9][0-9]*)")
                && entry.key().equals("dual-" + reference.substring(5, 45));
    }

    private static boolean sameContent(Actor actor, Input input, Entry row) {
        return row.part().equals(input.pin().partKey()) && actor.name().equals(row.author())
                && Long.toString(actor.id()).equals(row.evidence().actorId()) && row.steps().equals(input.steps())
                && input.conclusion().equals(row.conclusion())
                && (row.evidence().gaps().isEmpty() || List.of(UNKNOWN).equals(row.evidence().gaps()));
    }

    private static Save save(Context context, Input input, Entry prior, Target target, String step) {
        var links = target == null ? List.<Link>of() : List.of(new Link(target.id(), target.version(), "MAIN", step));
        String ref = context.reference() + (target == null ? "none:0" : target.id() + ":" + target.version());
        var save = new Save(input.pin(), prior == null ? context.key() : prior.key(),
                prior == null ? 0 : prior.version(), input.steps(), input.conclusion(), ref, links,
                target == null ? List.of(UNKNOWN) : List.of());
        save.validate(number(input.pin().questionId()));
        return save;
    }

    private Entry persist(Context context, Save save, Entry prior) {
        ledger.lockMethods(save.methods(), context.subject());
        if (prior != null) {
            if (prior.repeats(save, context.actor())) { return prior; }
            current(PENDING.equals(prior.status()) && prior.stamp() == null
                    && (prior.methods().isEmpty() || save.methods().equals(prior.links())));
        }
        long id = ledger.insert(save, context.actor());
        var row = latest(ledger.latest(save.pin(), context.subject()), save.pin(), save.solutionKey());
        current(row != null && row.id() == id && row.repeats(save, context.actor()));
        return row;
    }

    private Entry certify(Context context, Save save, Entry entry, String proof) {
        var review = new Review(save.pin(), save.solutionKey(), entry.version(), VERIFIED, proof);
        review.validate(number(save.pin().questionId()));
        var rows = ledger.latest(save.pin(), context.subject());
        current(context.ready() && gaps(entry).isEmpty() && !blocked(save.pin(), rows)
                && !conflicted(save.pin().partKey(), rows) && !proof.equals(save.evidenceRef()));
        ledger.certify(entry, review);
        var verified = latest(ledger.latest(save.pin(), context.subject()), save.pin(), save.solutionKey());
        current(verified != null && verified.id() == entry.id() && verified.stamp() != null);
        return verified;
    }
}
