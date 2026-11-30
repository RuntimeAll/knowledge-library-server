package com.ruoyi.knowledge.domain.dto;

import com.fasterxml.jackson.annotation.JsonFormat;

/** 教材目录覆盖说明采用独立版本，避免改变审核依赖的目录行版本。 */
public record KbOutlineCoverageUpdate(
        @JsonFormat(shape = JsonFormat.Shape.STRING) Long id,
        @JsonFormat(shape = JsonFormat.Shape.STRING) Long rowVersion,
        @JsonFormat(shape = JsonFormat.Shape.STRING) Long coverageVersion,
        String coverageStatus,
        String coverageNote) {
}
