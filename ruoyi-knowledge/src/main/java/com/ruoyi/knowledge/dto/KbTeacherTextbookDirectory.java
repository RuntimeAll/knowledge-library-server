package com.ruoyi.knowledge.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/** 教师题库筛选使用的教材目录公开字段。 */
public record KbTeacherTextbookDirectory(
        Resolution resolution,
        @JsonInclude(JsonInclude.Include.ALWAYS) Outline outline,
        List<Node> nodes) {
    public enum Resolution {
        MATCHED, NOT_FOUND, AMBIGUOUS
    }

    public record Outline(String id, String title) {
    }

    public record Node(
            String id,
            @JsonInclude(JsonInclude.Include.ALWAYS) String parentId,
            String title,
            int sortOrder) {
    }
}
