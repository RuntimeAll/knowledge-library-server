package com.ruoyi.knowledge.teachergrading;

import java.util.List;

public final class TeacherGradingSourceModels {
    private TeacherGradingSourceModels() {
    }

    public record Source(String taskId, String displayTitle, String resultId, int resultVersion,
            String manifestHash, long createdAt, long updatedAt) {
    }

    public record SourcePage(List<Source> rows, long total, int code, String msg) {
    }
}
