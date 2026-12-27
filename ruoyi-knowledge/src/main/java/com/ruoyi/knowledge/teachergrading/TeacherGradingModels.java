package com.ruoyi.knowledge.teachergrading;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import java.math.BigDecimal;
import java.util.List;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.annotation.JsonDeserialize;

public final class TeacherGradingModels {
    private TeacherGradingModels() {
    }

    public static final class StrictVersion extends ValueDeserializer<Integer> {
        @Override
        public Integer deserialize(JsonParser parser, DeserializationContext context) {
            if (parser.currentToken() != JsonToken.VALUE_NUMBER_INT) {
                return context.reportInputMismatch(Integer.class, "版本必须为整数");
            }
            return parser.getIntValue();
        }
    }

    public record Edit(String eventKey, String studentId, String action, String id,
            @JsonDeserialize(using = StrictVersion.class) Integer expectedVersion,
            String title, String subject, String submittedAt, String sourceRef, String materialId,
            @JsonDeserialize(using = StrictVersion.class) Integer materialStructureVersion,
            String sourceTaskId, String sourceResultId,
            @JsonDeserialize(using = StrictVersion.class) Integer sourceResultVersion,
            String sourceManifestHash, List<Answer> items) {
        @JsonAnySetter
        public void rejectUnknown(String name, Object ignored) {
            throw new IllegalArgumentException("批改请求含未开放的字段");
        }
    }

    public record Answer(String targetId, String positionKey, String unitKey, String questionId,
            String questionRowVersion, String answer, List<String> selectedOptions, String judgement,
            BigDecimal earnedScore, BigDecimal maxScore, List<String> errorReasons) {
        @JsonAnySetter
        public void rejectUnknown(String name, Object ignored) {
            throw new IllegalArgumentException("作答请求含未开放的字段");
        }
    }

    public record Page(List<Entry> rows, long total, int code, String msg) {
        public Page(List<Entry> rows, long total) {
            this(rows, total, 200, "查询成功");
        }
    }

    public record Entry(String id, String studentId, String studentName, String title, String subject,
            String submittedAt, String sourceRef, int version, int total, int reviewed, int correct,
            int wrong, int partial, int pending, BigDecimal earnedScore, BigDecimal maxScore) {
    }

    public record Detail(String id, String studentId, String studentName, String title, String subject,
            String submittedAt, String sourceRef, String materialId, Integer materialStructureVersion,
            String sourceTaskId, String sourceResultId, Integer sourceResultVersion, String sourceManifestHash, int version,
            int total, int reviewed, int correct, int wrong, int partial, int pending,
            BigDecimal earnedScore, BigDecimal maxScore, List<Item> items, List<Item> history) {
    }

    public record Item(String id, int version, int attempt, int revision, boolean current, boolean latestRevision,
            String action, String submittedAt, String positionKey, String unitKey, String questionId,
            String questionRowVersion, String bindingState, String captureState, String answer,
            List<String> selectedOptions, String judgement, BigDecimal earnedScore, BigDecimal maxScore,
            List<String> errorReasons, String supersedesId, String correctionOfId, String reviewedAt) {
    }

    public record Summary(String studentId, String studentName, int recordCount, int total, int reviewed,
            int correct, int wrong, int partial, int pending, int corrected, BigDecimal earnedScore,
            BigDecimal maxScore, List<Reason> errors) {
    }

    public record Reason(String reason, int count) {
    }
}
