package com.ruoyi.knowledge.dto;

import com.fasterxml.jackson.annotation.JsonFormat;
import java.util.List;
import tools.jackson.databind.annotation.JsonSerialize;
import tools.jackson.databind.ser.std.ToStringSerializer;

/** Replaces the selected chapters for a single textbook outline. */
public record KbKpChapterBindingPatch(
        @JsonFormat(shape = JsonFormat.Shape.STRING) Long outlineId,
        @JsonSerialize(contentUsing = ToStringSerializer.class) List<Long> nodeIds) {}
