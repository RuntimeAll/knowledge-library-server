package com.ruoyi.knowledge.composition;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.importing.KbCurrentPartProjection;
import com.ruoyi.knowledge.mapper.KbQuestionMapper;
import com.ruoyi.knowledge.review.KbQualityRead;
import com.ruoyi.knowledge.review.KbReviewService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Objects;

/** A composition version pins the position only. Every body in this projection is current at read time. */
@Service
public class KbPaperQuestionScopeService {
    private final KbCompositionService compositions;
    private final KbQuestionMapper questions;
    private final KbReviewService reviews;
    private final KbCurrentPartProjection projection;

    public KbPaperQuestionScopeService(KbCompositionService compositions, KbQuestionMapper questions,
            KbReviewService reviews, KbCurrentPartProjection projection) {
        this.compositions = compositions;
        this.questions = questions;
        this.reviews = reviews;
        this.projection = projection;
    }

    public record Query(String slotId, String partKey, String questionId, String rowVersion,
                        String contentRevisionId, String contentHash) {
        public Query {
            if (slotId == null || slotId.isBlank() || slotId.length() > 128 || !slotId.equals(slotId.strip())
                    || partKey != null && !partKey.matches("[A-Za-z0-9._-]{1,64}")
                    || questionId != null && !questionId.matches("[1-9][0-9]{0,18}")
                    || rowVersion != null && !rowVersion.matches("0|[1-9][0-9]{0,18}")
                    || contentRevisionId != null && !contentRevisionId.matches("[1-9][0-9]{0,18}")
                    || contentHash != null && !contentHash.matches("[a-f0-9]{64}")) {
                throw new ServiceException("题位、小问键或题版条件无效", 400);
            }
        }
    }

    public record Scope(String compositionId, int structureVersion, String slotId, int number, String questionId,
                        String rowVersion, String contentRevisionId, String contentHash, String partKey,
                        List<String> partKeys, String scope, boolean eligible, boolean usable,
                        List<String> missing, String stemHtml, String partHtml, List<String> assetIds) { }

    private record Position(String id, int version, String key, int number, String questionId) {
        Scope blocked(String reason) {
            // Never echo the requested revision or part as a successful binding.
            return new Scope(id, version, key, number, questionId, null, null, null, null, List.of(),
                    "POSITION_ONLY", false, false, List.of(reason), null, null, List.of());
        }
    }

    @KbQualityRead
    @Transactional(readOnly = true)
    public Scope read(long id, int version, Query query) {
        var position = locate(id, version, query.slotId());
        if (changed(query.questionId(), position.questionId())) { return position.blocked("QUESTION_MISMATCH"); }
        Long qid = Long.valueOf(position.questionId());
        var question = questions.selectById(qid);
        if (question == null || !qid.equals(question.getId()) || question.getRowVersion() == null
                || question.getStemHtml() == null || question.getStemHtml().isBlank()) {
            return position.blocked("QUESTION_UNAVAILABLE");
        }
        String row = question.getRowVersion().toString();
        String revision = Objects.toString(question.getContentRevisionId(), null);
        if (changed(query.rowVersion(), row)) { return position.blocked("ROW_VERSION_CHANGED"); }
        if (revision == null && (query.partKey() != null || query.contentRevisionId() != null)) {
            return position.blocked("CONTENT_REVISION_MISSING");
        }
        if (changed(query.contentRevisionId(), revision)) { return position.blocked("CONTENT_REVISION_CHANGED"); }

        question.setKpIds(questions.selectKpIds(qid));
        question.setAssetIds(questions.selectAssetIds(qid));
        String hash = reviews.contentHash(question);
        if (changed(query.contentHash(), hash)) { return position.blocked("CONTENT_HASH_CHANGED"); }
        var readiness = reviews.readiness(qid);
        if (readiness == null || !position.questionId().equals(readiness.questionId())
                || !row.equals(readiness.rowVersion()) || !Objects.equals(question.getStatus(), readiness.status())
                || hash == null || !hash.equals(readiness.contentHash())) {
            return position.blocked("READINESS_MISMATCH");
        }
        if (!"READY".equals(question.getStatus()) || !readiness.eligible()) {
            return position.blocked("QUESTION_NOT_ELIGIBLE");
        }
        var body = projection.read(question, query.partKey());
        if (body.missing() != null) { return position.blocked(body.missing()); }
        return new Scope(position.id(), version, position.key(), position.number(), position.questionId(),
                row, revision, hash, query.partKey(), body.partKeys(),
                query.partKey() == null ? "CURRENT_QUESTION" : "CURRENT_PART", true, true,
                List.of(), body.stemHtml(), body.partHtml(), body.assetIds());
    }

    private Position locate(long id, int version, String key) {
        if (id < 1 || version < 1) { throw new ServiceException("请指定有效的试卷编号及结构版本", 400); }
        var paper = compositions.version(id, version);
        if (!"EXAM".equals(paper.getString("type"))) { throw new ServiceException("该版本没有试卷题面", 404); }
        if (!CompositionRules.SCHEMA.equals(paper.getString("schemaVersion"))
                || !Long.toString(id).equals(paper.getString("compositionId"))
                || !Integer.valueOf(version).equals(paper.getInteger("structureVersion"))) {
            throw new ServiceException("试卷结构版本与请求不符", 409);
        }
        var slots = CompositionRules.orderedSlots(CompositionRules.validate(paper, false));
        for (int i = 0; i < slots.size(); i++) {
            var slot = slots.get(i);
            if (key.equals(slot.key())) {
                return new Position(Long.toString(id), version, key, i + 1, Long.toString(slot.questionId()));
            }
        }
        throw new ServiceException("该卷版没有此题位", 404);
    }

    private static boolean changed(String expected, String actual) {
        return expected != null && !expected.equals(actual);
    }
}
