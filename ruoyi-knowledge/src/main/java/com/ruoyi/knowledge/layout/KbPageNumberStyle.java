package com.ruoyi.knowledge.layout;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.ruoyi.common.exception.ServiceException;

/** A null value is reserved for compatibility with snapshots made before this field existed. */
public enum KbPageNumberStyle {
    CORN_FRAME,
    PLAIN,
    NONE;

    @JsonCreator
    public static KbPageNumberStyle fromRequest(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof String name) {
            for (KbPageNumberStyle style : values()) {
                if (style.name().equals(name)) {
                    return style;
                }
            }
        }
        throw new ServiceException("页码样式必须是 CORN_FRAME、PLAIN 或 NONE", 400);
    }
}
