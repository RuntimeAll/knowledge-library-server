package com.ruoyi.knowledge.solution;

import com.ruoyi.knowledge.importing.KbCurrentPartProjection;
import com.ruoyi.knowledge.review.KbQualityRead;
import com.ruoyi.knowledge.service.IKbQuestionService;
import com.ruoyi.knowledge.solution.SolutionContract.Actor;
import com.ruoyi.knowledge.solution.SolutionContract.Impact;
import com.ruoyi.knowledge.solution.SolutionContract.Item;
import com.ruoyi.knowledge.solution.SolutionContract.Pin;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.ruoyi.knowledge.solution.SolutionContract.current;
import static com.ruoyi.knowledge.solution.SolutionContract.valid;

/** 只读核对直接引用。原错题可在资格撤回后继续追溯，不允许据此再次选题。 */
@Service
public class RevisionImpact {
    private final IKbQuestionService questions;
    private final KbCurrentPartProjection projection;
    private final ImpactQueries queries;

    public RevisionImpact(IKbQuestionService questions, KbCurrentPartProjection projection, ImpactQueries queries) {
        this.questions = questions;
        this.projection = projection;
        this.queries = queries;
    }

    @KbQualityRead
    @Transactional(readOnly = true)
    public Impact read(long id, Pin pin, String kind, int page, int size, Actor actor, boolean permitted) {
        pin.validate(id);
        valid(kind != null && Set.of("CHILD", "PAPER", "RENDER", "PRODUCT").contains(kind)
                && page >= 1 && page <= 10000 && size >= 1 && size <= 50);
        if (!permitted) {
            return new Impact(pin, "FORBIDDEN", List.of("FORBIDDEN"), kind, List.of(), page, size, false);
        }
        verifySource(id, pin);
        int offset = (page - 1) * size;
        List<Item> rows;
        boolean limited = false;
        try {
            rows = switch (kind) {
                case "CHILD" -> queries.children(pin, size + 1, offset);
                case "PAPER" -> {
                    var papers = queries.papers(pin, size + 1, offset);
                    limited = papers.limited();
                    yield papers.items();
                }
                case "RENDER" -> queries.renders(pin, actor, size + 1, offset);
                default -> queries.products(pin, size + 1, offset);
            };
        } catch (QueryTimeoutException timeout) {
            return new Impact(pin, "INCOMPLETE", List.of("LIMITED"), kind, List.of(), page, size, false);
        }
        boolean more = rows.size() > size;
        var items = more ? List.copyOf(rows.subList(0, size)) : rows;
        var gaps = new java.util.ArrayList<String>();
        if (limited) { gaps.add("LIMITED"); }
        if (items.stream().anyMatch(i -> "UNVERIFIED".equals(i.status()))) { gaps.add("EVIDENCE_MISSING"); }
        return new Impact(pin, !gaps.isEmpty() ? "INCOMPLETE" : items.isEmpty() ? "EMPTY" : "OK",
                List.copyOf(gaps), kind, items, page, size, more);
    }

    private void verifySource(long id, Pin pin) {
        var q = questions.get(id);
        current(q != null && Objects.equals(q.getId(), id)
                && pin.rowVersion().equals(String.valueOf(q.getRowVersion()))
                && pin.contentRevisionId().equals(String.valueOf(q.getContentRevisionId()))
                && pin.contentHash().equals(q.getContentHash()));
        if (pin.partKey().isEmpty()) { return; }
        var body = projection.read(q, pin.partKey());
        current(body.missing() == null);
        int at = -1;
        for (String key : pin.requiresPartKeys()) {
            int next = body.partKeys().indexOf(key);
            current(next > at);
            at = next;
        }
        current(body.partKeys().indexOf(pin.partKey()) > at);
    }
}
