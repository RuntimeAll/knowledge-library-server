package com.ruoyi.knowledge.productlibrary;

import com.ruoyi.common.exception.ServiceException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Set;
import java.util.UUID;

final class ProductLibrarySupport {
    static final Set<String> ROLES = Set.of("MAIN", "ANSWER_INLINE", "ANSWER_ONLY", "SOURCE", "ATTACHMENT");
    private ProductLibrarySupport() { }
    static void check(boolean ok, String message, int code) {
        if (!ok) { throw new ServiceException(message, code); }
    }
    static long numeric(String value) {
        check(value != null && value.matches("[1-9][0-9]{0,18}"), "成品文件ID无效", 400);
        try { return Long.parseLong(value); }
        catch (NumberFormatException e) { throw new ServiceException("成品文件ID无效", 400); }
    }
    static String id() { return UUID.randomUUID().toString(); }
    static String hash(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
    static boolean answer(String role) { return "ANSWER_INLINE".equals(role) || "ANSWER_ONLY".equals(role); }
    static boolean legacyAnswer(String role) { return "INLINE_ANSWER".equals(role) || "ANSWER_ONLY".equals(role); }
    static String title(String value) {
        if (value == null) { return "未命名资料"; }
        return value.replaceFirst("\\s*[-—·]\\s*(学生版|题目版)$", "").strip();
    }
}
