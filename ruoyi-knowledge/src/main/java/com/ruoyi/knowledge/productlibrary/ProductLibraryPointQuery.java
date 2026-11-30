package com.ruoyi.knowledge.productlibrary;

/** Public picker query, intentionally distinct from catalogue and its internal derived filters. */
public class ProductLibraryPointQuery {
    private String parentId = "0", keyword, subject, outlineId;
    private Integer pageNum = 1, pageSize = 20;
    public String getParentId() { return parentId; }
    public void setParentId(String value) { parentId = value; }
    public String getKeyword() { return keyword; }
    public void setKeyword(String value) { keyword = value; }
    public String getSubject() { return subject; }
    public void setSubject(String value) { subject = value; }
    public String getOutlineId() { return outlineId; }
    public void setOutlineId(String value) { outlineId = value; }
    public Integer getPageNum() { return pageNum; }
    public void setPageNum(Integer value) { pageNum = value; }
    public Integer getPageSize() { return pageSize; }
    public void setPageSize(Integer value) { pageSize = value; }
}
