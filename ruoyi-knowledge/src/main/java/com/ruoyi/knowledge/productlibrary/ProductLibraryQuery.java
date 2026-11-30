package com.ruoyi.knowledge.productlibrary;

import com.ruoyi.knowledge.catalog.KbCatalogQuery;

/** Only the documented subset of catalogue filters is exposed by the library. */
public class ProductLibraryQuery extends KbCatalogQuery {
    private java.util.List<Long> kpTargetIds;
    private java.util.List<String> subjects;
    public java.util.List<String> getSubjects() { return subjects; }
    public void setSubjects(java.util.List<String> values) { subjects = values; }
    public java.util.List<Long> getKpTargetIds() { return kpTargetIds; }
    public void setKpTargetIds(java.util.List<Long> values) { kpTargetIds = values; }
    private Integer pageNum = 1;
    public Integer getPageNum() { return pageNum; }
    public void setPageNum(Integer value) { pageNum = value; }
    private Integer pageSize = 20;
    public Integer getPageSize() { return pageSize; }
    public void setPageSize(Integer value) { pageSize = value; }
    private String containsRole = null;
    public String getContainsRole() { return containsRole; }
    public void setContainsRole(String value) { containsRole = value; }
}
