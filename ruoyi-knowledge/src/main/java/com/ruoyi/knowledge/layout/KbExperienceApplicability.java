package com.ruoyi.knowledge.layout;

import com.alibaba.fastjson2.annotation.JSONField;
import com.fasterxml.jackson.annotation.JsonIgnore;

/** One exact task/exercise combination supported by a specific template version. */
public class KbExperienceApplicability {
    private Long versionId;
    private String taskType;
    private String exerciseTypeCode;

    public KbExperienceApplicability() { }

    public KbExperienceApplicability(String taskType, String exerciseTypeCode) {
        this.taskType = taskType;
        this.exerciseTypeCode = exerciseTypeCode;
    }

    @JsonIgnore
    @JSONField(serialize = false)
    public Long getVersionId() { return versionId; }
    public void setVersionId(Long value) { versionId = value; }
    public String getTaskType() { return taskType; }
    public void setTaskType(String value) { taskType = value; }
    public String getExerciseTypeCode() { return exerciseTypeCode; }
    public void setExerciseTypeCode(String value) { exerciseTypeCode = value; }
}
