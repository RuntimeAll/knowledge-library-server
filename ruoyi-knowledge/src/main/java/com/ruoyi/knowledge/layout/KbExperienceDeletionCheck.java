package com.ruoyi.knowledge.layout;

import java.util.List;

public record KbExperienceDeletionCheck(String experienceId, Mode mode, boolean blocked,
                                        List<Blocker> blockers, List<Blocker> historicalReferences) {
    public enum Mode { DELETE, ARCHIVE, BLOCKED }

    public enum Type {
        MANUAL_BINDING("手工绑定成品"),
        RETIRED_BINDING("已移出成品的绑定"),
        ARCHIVE_PRODUCT("归档成品"),
        RENDER_JOB("生成任务"),
        CLIENT_SUBMISSION("制作提交");

        private final String label;

        Type(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    public record Reference(String templateVersionId, String referenceId) {}

    public record Blocker(Type type, long total, List<Reference> references) {}

    public record Row(Type type, String templateVersionId, String referenceId, Long total) {}

    public record Result(List<String> archivedIds, List<String> deletedIds) {}
}
