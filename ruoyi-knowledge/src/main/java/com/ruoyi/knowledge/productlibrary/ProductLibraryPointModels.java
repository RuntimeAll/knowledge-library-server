package com.ruoyi.knowledge.productlibrary;

import java.util.List;

public final class ProductLibraryPointModels {
    private ProductLibraryPointModels() { }
    public record PathItem(String id, String label) { }
    public record Point(String id, String label, String parentId, boolean hasChildren, List<PathItem> path) { }
    public record Page(List<Point> rows, long total, int pageNum, int pageSize) { }
    public static final class Row {
        public long id; public Long parentId; public String label; public boolean hasChildren;
    }
    public static final class Ancestor {
        public long rootId, id; public Long parentId; public String label;
    }
}
