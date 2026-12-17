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
    private static final Set<String> EXAM_TYPES = Set.of("UNIT", "WEEKLY", "MONTHLY", "MIDTERM",
            "FINAL", "ENTRANCE", "PLACEMENT", "DIAGNOSTIC", "MOCK", "COMPETITION", "OTHER");
    private static final List<String> GRADE_LABELS = List.of(
            "一年级", "二年级", "三年级", "四年级", "五年级", "六年级", "七年级", "八年级", "九年级");

    private KbCompositionQuery() {
    }

    public record Filters(String title, String type, String status, String subject,
            String textbookVersion, String grade, String term, Integer examYear, String regionCode,
            String examType) {
        public Filters(String title, String type, String status) {
            this(title, type, status, null, null, null, null);
        }

        public Filters(String title, String type, String status, String subject,
                String textbookVersion, String grade, String term) {
            this(title, type, status, subject, textbookVersion, grade, term, null, null, null);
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
            regionCode = optional(regionCode);
            examType = optional(examType);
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
            if (examYear != null && (examYear < 1900 || examYear > 2100)) {
                throw new ServiceException("卷库年份需为 1900 至 2100", 400);
            }
            if (regionCode != null && !regionCode.matches("CN|[0-9]{8}")) {
                throw new ServiceException("卷库地区代码无效", 400);
            }
            if (examType != null && !EXAM_TYPES.contains(examType)) {
                throw new ServiceException("卷库考试类型无效", 400);
            }
        }

        public boolean textbookFiltered() {
            return subject != null || textbookVersion != null || grade != null || term != null;
        }

        public boolean sourceFiltered() {
            return textbookFiltered() || examYear != null || regionCode != null || examType != null;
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
