package com.ruoyi.knowledge.teachergrading;

import com.ruoyi.knowledge.teachergrading.TeacherGradingModels.Answer;
import com.ruoyi.knowledge.teachergrading.TeacherGradingModels.Edit;
import java.math.BigDecimal;

/** Internal MyBatis projections. Public DTOs never return ownership, evidence JSON or event fingerprints. */
public final class GradingJournal {
    private GradingJournal() {
    }

    public record Header(long id, long studentId, String studentName, String title, String subject,
            String submittedAt, String sourceRef, String materialId, Integer materialStructureVersion, int version) {
    }

    public record Stats(long recordId, int recordCount, int total, int correct, int wrong, int partial,
            int corrected, BigDecimal earnedScore, BigDecimal maxScore) {
        public int reviewed() {
            return correct + wrong + partial;
        }

        public int pending() {
            return total - reviewed();
        }
    }

    public record Receipt(long recordId, int version, String hash) {
    }

    public static final class Event {
        public Long id;
        public final Edit edit;
        public final String hash;
        public final Long recordId;
        public final int version;
        public final String kind;

        public Event(Edit edit, String hash, Long recordId, int version, String kind) {
            this.edit = edit;
            this.hash = hash;
            this.recordId = recordId;
            this.version = version;
            this.kind = kind;
        }
    }

    public record Question(long id, long rowVersion, String subject, String evidence) {
    }

    public record Write(int line, int attempt, int revision, String submittedAt, Long supersedesId,
            Long correctionOfId, String bindingState, String evidence, String captureState, Answer answer) {
    }

    public record Response(long id, int line, int version, int attempt, int revision, String action,
            String submittedAt, String positionKey, String unitKey, String questionId, String questionRowVersion,
            String bindingState, String captureState, String judgement, BigDecimal earnedScore, BigDecimal maxScore,
            String supersedesId, String correctionOfId, String reviewedAt, String evidence) {
    }

    public record Child(long parentId, String kind, String itemKey, int entryNo, String value) {
    }

    public record ResponseKey(long id, int line) {
    }
}
