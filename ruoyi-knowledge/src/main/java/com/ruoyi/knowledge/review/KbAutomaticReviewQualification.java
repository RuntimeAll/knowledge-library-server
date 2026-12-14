package com.ruoyi.knowledge.review;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.knowledge.domain.KbQuestion;
import com.ruoyi.knowledge.importing.QuestionIntakeRevisionProof;
import com.ruoyi.knowledge.importing.QuestionSharedContentService;
import com.ruoyi.knowledge.mapper.KbAutomaticReviewMapper;
import com.ruoyi.knowledge.mapper.KbAutomaticReviewMapper.DeclaredSource;
import com.ruoyi.knowledge.review.ReviewModels.Check;
import java.time.LocalDate;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Extra qualification for automatically publishing a new public V2 intake. */
@Component
public class KbAutomaticReviewQualification {
    private final KbAutomaticReviewMapper mapper;
    private final QuestionSharedContentService shared;
    private final LocalDate notBefore;
    private final QuestionIntakeRevisionProof revisionProof;

    KbAutomaticReviewQualification(KbAutomaticReviewMapper mapper, QuestionSharedContentService shared, String notBefore) {
        this(mapper, shared, notBefore, null);
    }

    @Autowired
    public KbAutomaticReviewQualification(KbAutomaticReviewMapper mapper, QuestionSharedContentService shared,
            @Value("${knowledge.review.auto-approval-not-before:2026-12-14}") String notBefore,
            QuestionIntakeRevisionProof revisionProof) {
        this.mapper = mapper;
        this.shared = shared;
        this.revisionProof = revisionProof;
        // Both stored DATETIME values are compared with midnight in the database's recorded calendar.
        this.notBefore = LocalDate.parse(notBefore);
    }

    Long currentContentRevisionId(Long id) {
        return shared.publicRevisionId(id);
    }

    boolean currentRevisionExistedAt(long questionId, long revisionId, long rowVersion) {
        return mapper.currentRevisionExistedAt(questionId, revisionId, rowVersion);
    }

    List<Long> verifiedUpdateItems(ReviewModels.AutoBatchItem item, String actor, long anchorVersion, boolean approved) {
        return revisionProof == null ? List.of() : revisionProof.verifiedUpdateItems(
                item.questionId(), actor, notBefore, anchorVersion, approved, item.rowVersion(), item.contentRevisionId());
    }

    List<Check> checks(KbQuestion question, String actor, String clientKey) {
        JSONObject record = JSON.parseObject(question.getV2RecordJson());
        boolean committed = record != null && "kb-question-records/v2".equals(record.getString("schemaVersion"))
                && mapper.hasCommittedIntake(question.getId(), actor, clientKey, notBefore);
        Check origin = new Check("AUTO_INTAKE_ORIGIN",
                "须绑定资料账号自 " + notBefore + " 起成功创建或派生的公共 V2 录题条目", committed);
        if (!committed) {
            return List.of(origin);
        }
        var sources = mapper.sourceEvidence(question.getId());
        JSONObject snapshot = record.getJSONObject("sourceSnapshot");
        Object sourceClaim = "EXTRACTED".equals(question.getCreationKind()) && snapshot != null
                ? snapshot.get("sourceId") : null;
        Long sourceId = declaredSourceId(sourceClaim);
        DeclaredSource declared = sourceId == null ? null : mapper.declaredSource(question.getId(), sourceId);
        return List.of(origin,
                new Check("AUTO_SOURCE", "转录须有原件定位及图件核对，原创须有创作说明", sourceRecorded(question, record)),
                new Check("AUTO_SOURCE_RECORD", "转录登记的资料来源须存在，已关联附件须就绪",
                        sourceClaim == null || declared != null && !declared.invalidAttachments()),
                new Check("AUTO_SOURCE_REJECTED", "题目出处或原卷身份已被显式拒绝",
                        (declared == null || !declared.rejected())
                                && sources.stream().noneMatch(KbAutomaticReviewMapper.SourceEvidence::rejected)),
                new Check("AUTO_EXAM_EVIDENCE", "考试出处须绑定可核实原卷、原题位置和当前题干",
                        (declared == null || !declared.missingExamOccurrence())
                                && sources.stream().noneMatch(KbAutomaticReviewMapper.SourceEvidence::missingExamEvidence)),
                new Check("AUTO_DUPLICATE", "库内已有同科同题干，请查看既有题并复用",
                        !mapper.hasPriorExactStem(question.getId(), question.getSubject(), question.getStemHash())));
    }

    private static Long declaredSourceId(Object value) {
        if (!(value instanceof String id) || !id.matches("[1-9][0-9]{0,18}")) {
            return null;
        }
        try {
            return Long.valueOf(id);
        } catch (NumberFormatException outOfRange) {
            return null;
        }
    }

    private static boolean sourceRecorded(KbQuestion question, JSONObject record) {
        return switch (question.getCreationKind()) {
            case "AUTHORED" -> hasText(record, "authorshipNote");
            case "EXTRACTED" -> {
                JSONObject snapshot = record.getJSONObject("sourceSnapshot");
                JSONObject intake = snapshot == null ? null : snapshot.getJSONObject("intakeEvidence");
                JSONObject ref = intake == null ? null : intake.getJSONObject("sourceRef");
                yield ref != null && hasText(ref, "input") && hasText(ref, "locator")
                        && intake.get("sourceHasFigure") instanceof Boolean sourceHasFigure
                        && (!sourceHasFigure || Boolean.TRUE.equals(question.getHasImage()));
            }
            case "DERIVED" -> true; // The standard ORIGIN check validates the complete frozen mother-question lineage.
            default -> false;
        };
    }

    private static boolean hasText(JSONObject value, String key) {
        return value.get(key) instanceof String text && !text.isBlank();
    }
}
