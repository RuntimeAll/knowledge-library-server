package com.ruoyi.knowledge.layout;

import com.alibaba.fastjson2.*;
import com.ruoyi.knowledge.catalog.*;
import com.ruoyi.knowledge.domain.*;

import java.util.*;

public class KbExperienceVersion extends com.ruoyi.common.core.domain.BaseEntity {
    private Long id;
    private Long rowVersion;
    private Long experienceId;
    private String name;
    private Integer versionNo;
    private String status;
    private String schemaVersion;
    private String fieldSchemaJson;
    private String defaultValuesJson;
    private String definitionJson;
    private String definitionHash;
    private String v2DefinitionJson;
    private Map<String, Object> v2Definition;
    private String idempotencyKey;
    private Integer expectedVersionNo;

    @com.fasterxml.jackson.annotation.JsonProperty(access = com.fasterxml.jackson.annotation.JsonProperty.Access.WRITE_ONLY)
    public String getIdempotencyKey() { return idempotencyKey; }
    public void setIdempotencyKey(String value) { idempotencyKey = value; }

    @com.fasterxml.jackson.annotation.JsonProperty(access = com.fasterxml.jackson.annotation.JsonProperty.Access.WRITE_ONLY)
    public Integer getExpectedVersionNo() { return expectedVersionNo; }
    public void setExpectedVersionNo(Integer value) { expectedVersionNo = value; }

    @com.fasterxml.jackson.annotation.JsonIgnore
    @com.alibaba.fastjson2.annotation.JSONField(serialize = false)
    public String getV2DefinitionJson() { return v2DefinitionJson; }
    public void setV2DefinitionJson(String value) { v2DefinitionJson = value; }

    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public Map<String, Object> getV2Definition() { return v2Definition; }

    public void setV2Definition(Map<String, Object> value) {
        v2Definition = value;
        v2DefinitionJson = value == null ? null : JSON.toJSONString(value);
    }

    public void includeV2Definition() {
        if (v2DefinitionJson != null) {
            v2Definition = JSON.parseObject(v2DefinitionJson);
            v2Definition.remove("_saveKey");
            v2Definition.remove("_saveRequestHash");
        }
    }
    private String changeNote;
    private String publishBy;
    private Date publishTime;
    private List<KbTemplateField> fieldSchema;
    private JSONObject defaultValues;
    private KbTemplateDefinition definition;
    private List<KbLayoutAsset> assets;
    private List<KbExperienceApplicability> applicability;
    private String applicabilityHash;

    @com.fasterxml.jackson.annotation.JsonFormat(
            shape = com.fasterxml.jackson.annotation.JsonFormat.Shape.STRING)
    public Long getId() {
        return id;
    }

    public void setId(Long value) {
        id = value;
    }

    @com.fasterxml.jackson.annotation.JsonFormat(
            shape = com.fasterxml.jackson.annotation.JsonFormat.Shape.STRING)
    public Long getRowVersion() {
        return rowVersion;
    }

    public void setRowVersion(Long value) {
        rowVersion = value;
    }

    @com.fasterxml.jackson.annotation.JsonFormat(
            shape = com.fasterxml.jackson.annotation.JsonFormat.Shape.STRING)
    public Long getExperienceId() {
        return experienceId;
    }

    public void setExperienceId(Long value) {
        experienceId = value;
    }

    public String getName() {
        return name;
    }

    public void setName(String value) {
        name = value;
    }

    public Integer getVersionNo() {
        return versionNo;
    }

    public void setVersionNo(Integer value) {
        versionNo = value;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String value) {
        status = value;
    }

    public String getSchemaVersion() {
        return schemaVersion;
    }

    public void setSchemaVersion(String value) {
        schemaVersion = value;
    }

    @com.fasterxml.jackson.annotation.JsonIgnore
    @com.alibaba.fastjson2.annotation.JSONField(serialize = false)
    public String getFieldSchemaJson() {
        return fieldSchemaJson;
    }

    public void setFieldSchemaJson(String value) {
        fieldSchemaJson = value;
    }

    @com.fasterxml.jackson.annotation.JsonIgnore
    @com.alibaba.fastjson2.annotation.JSONField(serialize = false)
    public String getDefaultValuesJson() {
        return defaultValuesJson;
    }

    public void setDefaultValuesJson(String value) {
        defaultValuesJson = value;
    }

    @com.fasterxml.jackson.annotation.JsonIgnore
    @com.alibaba.fastjson2.annotation.JSONField(serialize = false)
    public String getDefinitionJson() {
        return definitionJson;
    }

    public void setDefinitionJson(String value) {
        definitionJson = value;
    }

    public String getDefinitionHash() {
        return definitionHash;
    }

    public void setDefinitionHash(String value) {
        definitionHash = value;
    }

    public String getChangeNote() {
        return changeNote;
    }

    public void setChangeNote(String value) {
        changeNote = value;
    }

    public String getPublishBy() {
        return publishBy;
    }

    public void setPublishBy(String value) {
        publishBy = value;
    }

    public Date getPublishTime() {
        return publishTime;
    }

    public void setPublishTime(Date value) {
        publishTime = value;
    }

    public List<KbTemplateField> getFieldSchema() {
        return fieldSchema;
    }

    public void setFieldSchema(List<KbTemplateField> value) {
        fieldSchema = value;
    }

    public JSONObject getDefaultValues() {
        return defaultValues;
    }

    public void setDefaultValues(JSONObject value) {
        defaultValues = value;
    }

    public KbTemplateDefinition getDefinition() {
        return definition;
    }

    public void setDefinition(KbTemplateDefinition value) {
        definition = value;
    }

    public List<KbExperienceApplicability> getApplicability() {
        return applicability;
    }

    public void setApplicability(List<KbExperienceApplicability> value) {
        applicability = value;
    }

    public String getApplicabilityHash() {
        return applicabilityHash;
    }

    public void setApplicabilityHash(String value) {
        applicabilityHash = value;
    }

    public List<KbLayoutAsset> getAssets() {
        return assets;
    }

    public void setAssets(List<KbLayoutAsset> value) {
        assets = value;
    }
}
