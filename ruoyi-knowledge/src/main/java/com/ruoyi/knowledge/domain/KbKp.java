package com.ruoyi.knowledge.domain;

import com.ruoyi.common.core.domain.BaseEntity;

import java.util.List;
import com.ruoyi.knowledge.dto.KbKpChapterBindingPatch;
import com.ruoyi.knowledge.dto.KbKpOutlineBinding;
import com.ruoyi.knowledge.dto.KbKpChapterReview;
import com.fasterxml.jackson.annotation.JsonProperty;

/** 可复用考点及嵌套、组合关系。 */
public class KbKp extends BaseEntity implements com.ruoyi.knowledge.review.KbQualityImpact {
    private java.util.List<String> affectedQuestionIds = java.util.List.of();
    @com.fasterxml.jackson.annotation.JsonProperty(access = com.fasterxml.jackson.annotation.JsonProperty.Access.READ_ONLY)
    public java.util.List<String> getAffectedQuestionIds() { return affectedQuestionIds; }
    public void setAffectedQuestionIds(java.util.List<String> value) { affectedQuestionIds = value; }

    private Long id;
    private Long rowVersion;
    private String name;
    private String description;
    private String subject;
    private Long parentId;
    private Long rootId;
    private String rootName;
    private Integer depth;
    private List<Long> outlineIds;
    private List<KbKpChapterBindingPatch> chapterBindings;
    private List<KbKpOutlineBinding> outlineBindings;
    private Long outlineId;
    private Long outlineNodeId;
    private Boolean missingChapter;
    private String chapterIssue;
    private boolean lacksConfirmedChapter;
    private boolean chapterConflict;
    private List<KbKpChapterReview.Issue> chapterIssues = List.of();

    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
    public String getChapterIssue() { return chapterIssue; }
    public void setChapterIssue(String value) { chapterIssue = value; }
    public void setLacksConfirmedChapter(boolean value) { lacksConfirmedChapter = value; }
    public void setChapterConflict(boolean value) { chapterConflict = value; }
    public void setChapterIssues(List<KbKpChapterReview.Issue> value) { chapterIssues = value; }

    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    public KbKpChapterReview getChapterReview() {
        return new KbKpChapterReview(lacksConfirmedChapter, chapterConflict, chapterIssues);
    }

    private List<Long> nestedIds;
    private List<Long> componentIds;

    @com.fasterxml.jackson.annotation.JsonFormat(
            shape = com.fasterxml.jackson.annotation.JsonFormat.Shape.STRING)
    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    @com.fasterxml.jackson.annotation.JsonFormat(
            shape = com.fasterxml.jackson.annotation.JsonFormat.Shape.STRING)
    public Long getRowVersion() {
        return rowVersion;
    }

    public void setRowVersion(Long rowVersion) {
        this.rowVersion = rowVersion;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public String getSubject() { return subject; }
    public void setSubject(String subject) { this.subject = subject; }
    @com.fasterxml.jackson.annotation.JsonFormat(shape = com.fasterxml.jackson.annotation.JsonFormat.Shape.STRING)
    public Long getParentId() { return parentId; }
    public void setParentId(Long parentId) { this.parentId = parentId; }
    @com.fasterxml.jackson.annotation.JsonFormat(shape = com.fasterxml.jackson.annotation.JsonFormat.Shape.STRING)
    public Long getRootId() { return rootId; }
    public void setRootId(Long rootId) { this.rootId = rootId; }
    public String getRootName() { return rootName; }
    public void setRootName(String rootName) { this.rootName = rootName; }
    public Integer getDepth() { return depth; }
    public void setDepth(Integer depth) { this.depth = depth; }
    @tools.jackson.databind.annotation.JsonSerialize(contentUsing = tools.jackson.databind.ser.std.ToStringSerializer.class)
    public List<Long> getOutlineIds() { return outlineIds; }
    public void setOutlineIds(List<Long> outlineIds) { this.outlineIds = outlineIds; }
    @com.fasterxml.jackson.annotation.JsonProperty(access = com.fasterxml.jackson.annotation.JsonProperty.Access.WRITE_ONLY)
    public List<KbKpChapterBindingPatch> getChapterBindings() { return chapterBindings; }
    public void setChapterBindings(List<KbKpChapterBindingPatch> value) { chapterBindings = value; }
    public List<KbKpOutlineBinding> getOutlineBindings() { return outlineBindings; }
    public void setOutlineBindings(List<KbKpOutlineBinding> outlineBindings) { this.outlineBindings = outlineBindings; }
    public Long getOutlineId() { return outlineId; }
    public void setOutlineId(Long outlineId) { this.outlineId = outlineId; }
    public Long getOutlineNodeId() { return outlineNodeId; }
    public void setOutlineNodeId(Long outlineNodeId) { this.outlineNodeId = outlineNodeId; }
    @com.fasterxml.jackson.annotation.JsonProperty(access = com.fasterxml.jackson.annotation.JsonProperty.Access.WRITE_ONLY)
    public Boolean getMissingChapter() { return missingChapter; }
    public void setMissingChapter(Boolean value) { missingChapter = value; }

    @tools.jackson.databind.annotation.JsonSerialize(
            contentUsing = tools.jackson.databind.ser.std.ToStringSerializer.class)
    public List<Long> getNestedIds() {
        return nestedIds;
    }

    public void setNestedIds(List<Long> nestedIds) {
        this.nestedIds = nestedIds;
    }

    @tools.jackson.databind.annotation.JsonSerialize(
            contentUsing = tools.jackson.databind.ser.std.ToStringSerializer.class)
    public List<Long> getComponentIds() {
        return componentIds;
    }

    public void setComponentIds(List<Long> componentIds) {
        this.componentIds = componentIds;
    }
}
