package com.ruoyi.knowledge.composition;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.ruoyi.common.exception.ServiceException;

/** Read contract for the composition catalogue and retained structure versions. */
public final class KbCompositionQuery {
    private static final Set<String> TYPES = Set.of("EXAM", "WORKBOOK", "TOPIC", "DAILY_CHECKIN");
    private static final Set<String> STATUSES = Set.of("DRAFT", "FINALIZED");
    private static final Set<String> SUBJECTS = Set.of("MATH", "SCIENCE");
    private static final Set<String> TERMS = Set.of("FIRST", "SECOND");
    private static final List<String> GRADE_LABELS = List.of(
            "一年级", "二年级", "三年级", "四年级", "五年级", "六年级", "七年级", "八年级", "九年级");

    private KbCompositionQuery() {
    }

    public record Filters(String title, String type, String status, String subject,
            String textbookVersion, String grade, String term) {
        public Filters(String title, String type, String status) {
            this(title, type, status, null, null, null, null);
        }

        public Filters {
            title = title == null || title.isBlank() ? null : title.strip();
            if (title != null && title.length() > 200) {
                throw new ServiceException("卷库标题关键词最多 200 字", 400);
            }
            if (type != null && !TYPES.contains(type)) {
                throw new ServiceException("卷库类型无效", 400);
            }
            if (status != null && !STATUSES.contains(status)) {
                throw new ServiceException("卷库状态无效", 400);
            }
            subject = optional(subject);
            textbookVersion = optional(textbookVersion);
            grade = optional(grade);
            term = optional(term);
            if (subject != null && !SUBJECTS.contains(subject)) {
                throw new ServiceException("卷库学科无效", 400);
            }
            if (textbookVersion != null && textbookVersion.length() > 100) {
                throw new ServiceException("教材版本最多 100 字", 400);
            }
            if (grade != null && !grade.matches("G[1-9]")) {
                throw new ServiceException("卷库年级需为 G1 至 G9", 400);
            }
            if (term != null && !TERMS.contains(term)) {
                throw new ServiceException("卷库册别需为 FIRST 或 SECOND", 400);
            }
        }

        public boolean textbookFiltered() {
            return subject != null || textbookVersion != null || grade != null || term != null;
        }

        public String gradeLabel() {
            return grade == null ? null : GRADE_LABELS.get(grade.charAt(1) - '1');
        }

        private static String optional(String value) {
            return value == null || value.isBlank() ? null : value.strip();
        }
    }

    public record Entry(@JsonFormat(shape = JsonFormat.Shape.STRING) Long id, String title, String type,
            String status, Integer structureVersion, Integer positionCount, String scoringMode,
            @JsonFormat(shape = JsonFormat.Shape.STRING) Long legacySourceId) {
    }

    public record Version(Integer structureVersion, String status, Integer positionCount, LocalDateTime createdAt) {
    }
}
