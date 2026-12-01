package com.ruoyi.knowledge.html;

import java.util.List;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.ruoyi.common.exception.ServiceException;

/** Nullable fields mean omitted; explicit empty strings and lists mean clear. */
public record HtmlMetadata(String title, String subject, String questionType, String difficulty,
                           List<Long> kpIds, String sourceNote, List<Long> auxiliaryParentIds,
                           String operation, String changeNote, String preservedNote, String contentKind,
                           String layoutMode, String unitKind, String paginationMode, String layoutNote,
                           java.math.BigDecimal difficultyCoefficient) {
    public HtmlMetadata {
        if (difficultyCoefficient != null && (difficultyCoefficient.signum() < 0
                || difficultyCoefficient.compareTo(java.math.BigDecimal.ONE) > 0))
            throw new ServiceException("difficultyCoefficient 须为 0 至 1 的数值", 400);
    }

    public HtmlMetadata(String title, String subject, String questionType, String difficulty,
                        List<Long> kpIds, String sourceNote, List<Long> auxiliaryParentIds,
                        String operation, String changeNote, String preservedNote, String contentKind,
                        String layoutMode, String unitKind, String paginationMode, String layoutNote) {
        this(title, subject, questionType, difficulty, kpIds, sourceNote, auxiliaryParentIds, operation, changeNote,
                preservedNote, contentKind, layoutMode, unitKind, paginationMode, layoutNote, null);
    }

    @JsonAnySetter
    public void unknown(String name, Object value) {
        throw new ServiceException("metadata包含未定义字段：" + name, 400);
    }

    public static HtmlMetadata empty() {
        return new HtmlMetadata(null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null);
    }
}
