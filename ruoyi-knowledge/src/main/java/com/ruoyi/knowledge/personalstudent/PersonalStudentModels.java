package com.ruoyi.knowledge.personalstudent;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.LocalDateTime;
import java.util.List;
import tools.jackson.databind.JsonNode;

public final class PersonalStudentModels {
    private PersonalStudentModels() {
    }

    public record Edit(String name, Integer gradeNo, Integer gradeYear, String subject,
            String textbookVersion, String parentPhone, String color, String rowVersion) {
    }

    public record Archive(Boolean archived, String rowVersion) {
        @JsonCreator(mode = JsonCreator.Mode.PROPERTIES)
        public static Archive fromJson(@JsonProperty("archived") JsonNode archived,
                @JsonProperty("rowVersion") String rowVersion) {
            return new Archive(archived != null && archived.isBoolean() ? archived.booleanValue() : null, rowVersion);
        }
    }

    public record Page(List<View> rows, long total, int code, String msg) {
        public Page(List<View> rows, long total) {
            this(rows, total, 200, "查询成功");
        }
    }

    public record View(String id, String rowVersion, String name, Integer gradeNo, Integer gradeYear,
            Integer currentGradeNo, String gradeLabel, String subject, String textbookVersion,
            String parentPhoneMask, @JsonInclude(JsonInclude.Include.NON_NULL) String parentPhone,
            String color, boolean archived, LocalDateTime createTime, LocalDateTime updateTime) {
    }

    public record Row(long id, long rowVersion, String name, Integer gradeNo, Integer gradeYear,
            String subject, String textbookVersion, String parentPhoneMask, String parentPhone,
            String color, boolean archived, LocalDateTime createTime, LocalDateTime updateTime) {
    }

    public static final class Values {
        public Long id;
        public final String name;
        public final Integer gradeNo;
        public final Integer gradeYear;
        public final String subject;
        public final String textbookVersion;
        public final String parentPhone;
        public final String color;

        public Values(String name, Integer gradeNo, Integer gradeYear, String subject, String textbookVersion,
                String parentPhone, String color) {
            this.name = name;
            this.gradeNo = gradeNo;
            this.gradeYear = gradeYear;
            this.subject = subject;
            this.textbookVersion = textbookVersion;
            this.parentPhone = parentPhone;
            this.color = color;
        }
    }
}
