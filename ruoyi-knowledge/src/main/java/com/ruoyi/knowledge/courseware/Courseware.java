package com.ruoyi.knowledge.courseware;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.SecurityUtils;
import java.util.List;

/** Shared transport types. Asset and work identifiers never pass through JavaScript numbers. */
public final class Courseware {
    private Courseware() {}
    public record Folder(String id, String parentId, String name, int sortOrder, String outlineNodeId) {}
    public record FolderCommand(String id, String parentId, String name, Integer sortOrder, String outlineNodeId) {}
    public record Update(String workId, String title, String folderId, Boolean isPublic, String keywords) {}
    public record Upload(String workId, String title, String folderId, String keywords,
                         String legacyPath, String onlineUrl, String expectedSha256) {}
    public record Row(String workId, String title, String folderId, String path, String format,
                      String sha256, long size, long updatedAt, String keywords, String legacyPath,
                      boolean isPublic, String onlineUrl, boolean offline, String coverAssetId) {}
    public record Page(List<Row> rows, long total, List<Folder> folders) {}
    public record Query(String folderId, String q, String sort, int pageNum, int pageSize, String format, Boolean isPublic) {}
    static void check(boolean value, String message, int code) {
        if (!value) { throw new ServiceException(message, code); }
    }
    static void admin() {
        check(SecurityUtils.isAdmin(), "仅最高管理员可管理课件", 403);
    }
    static String id(String s) {
        check(s != null && s.matches("[A-Za-z0-9_.:-]{1,64}") && !s.equals(".") && !s.equals(".."), "标识无效",400);
        return s;
    }
    static String optional(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }
    static String label(String input, int max) {
        var s = optional(input);
        check(s != null && s.length() <= max && !s.equals(".") && !s.equals("..") && !s.contains("/")
            && !s.contains("\\") && s.chars().noneMatch(Character::isISOControl), "名称为空、超长或含路径字符",400);
        return s;
    }
}
