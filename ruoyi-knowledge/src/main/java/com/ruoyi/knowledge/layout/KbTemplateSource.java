package com.ruoyi.knowledge.layout;

import java.util.List;

/** References immutable, downloadable source assets; it is not an execution contract. */
public class KbTemplateSource {
    private String entryResourceKey;
    private String manifestResourceKey;
    private String instructionResourceKey;
    private List<String> outputFormats;

    public String getEntryResourceKey() { return entryResourceKey; }
    public void setEntryResourceKey(String value) { entryResourceKey = value; }
    public String getManifestResourceKey() { return manifestResourceKey; }
    public void setManifestResourceKey(String value) { manifestResourceKey = value; }
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public String getInstructionResourceKey() { return instructionResourceKey; }
    public void setInstructionResourceKey(String value) { instructionResourceKey = value; }
    public List<String> getOutputFormats() { return outputFormats; }
    public void setOutputFormats(List<String> value) { outputFormats = value; }

    @com.fasterxml.jackson.annotation.JsonAnySetter
    public void rejectUnknown(String name, Object value) {
        throw new com.ruoyi.common.exception.ServiceException("未定义源模板字段：" + name, 400);
    }
}
