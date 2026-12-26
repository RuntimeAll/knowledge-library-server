package com.ruoyi.knowledge.search;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.domain.KbQuestion;
import com.ruoyi.knowledge.importing.KbCurrentPartProjection;
import com.ruoyi.knowledge.service.IKbQuestionService;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** Resolve the exact same question and dependency projection used for strict search, once per receipt. */
@Component
public class TeachingProjection {
    private final FindQuestionBody body;
    private final IKbQuestionService questions;
    private final KbCurrentPartProjection projection;

    public TeachingProjection(FindQuestionBody body, IKbQuestionService questions, KbCurrentPartProjection projection) {
        this.body = body;
        this.questions = questions;
        this.projection = projection;
    }

    public record Part(String key, String stem, List<String> requires) {}

    public List<Part> parts(Map<String, Object> pin, boolean ready, String owner) {
        KbQuestion q;
        if (ready) {
            q = body.pinned(pin, true);
        } else {
            q = questions.get(Long.valueOf(pin.get("questionId").toString()));
            if (q == null || !owner.equals(q.getCreateBy()) || !"DRAFT".equals(q.getStatus())) { throw changed(); }
        }
        var pieces = body.parts(q);
        if (pieces.isEmpty() || pieces.size() > 64 || !"EXERCISE".equals(q.getContentKind())) { throw changed(); }
        if (!ready) {
            var first = new java.util.HashMap<>(pin);
            first.put("partKey", pieces.get(0).part());
            first.put("requiresPartKeys", pieces.get(0).requires());
            if (!body.matchesOwnDraft(first, owner)) { throw changed(); }
        }
        return pieces.stream().map(piece -> {
            if (!piece.part().isEmpty() && projection.read(q, piece.part()).missing() != null) { throw changed(); }
            return new Part(piece.part(), (piece.common() + " " + piece.prompt()).strip(), piece.requires());
        }).toList();
    }

    private static ServiceException changed() {
        return new ServiceException("题版或小问不能核对", 409);
    }
}
