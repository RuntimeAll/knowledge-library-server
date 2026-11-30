package com.ruoyi.knowledge.composition;

import java.time.LocalDateTime;
import java.util.Set;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.ruoyi.common.exception.ServiceException;

/** Read contract for the composition catalogue and retained structure versions. */
public final class KbCompositionQuery {
    private static final Set<String> TYPES = Set.of("EXAM", "WORKBOOK", "TOPIC", "DAILY_CHECKIN");
    private static final Set<String> STATUSES = Set.of("DRAFT", "FINALIZED");

    private KbCompositionQuery() {
    }

    public record Filters(String title, String type, String status) {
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
        }
    }

    public record Entry(@JsonFormat(shape = JsonFormat.Shape.STRING) Long id, String title, String type,
            String status, Integer structureVersion, Integer positionCount, String scoringMode,
            @JsonFormat(shape = JsonFormat.Shape.STRING) Long legacySourceId) {
    }

    public record Version(Integer structureVersion, String status, Integer positionCount, LocalDateTime createdAt) {
    }
}
