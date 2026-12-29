package com.ruoyi.knowledge.personalquestion;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.SecurityUtils;
import com.ruoyi.knowledge.mapper.PersonalLayoutMapper;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Opaque source bytes. Never execute or return the user's document as browser HTML. */
@Service
public class PersonalLayoutService {
    public record Request(String sourceKey, String title, String htmlBase64) {}
    public record Edition(String id, String sourceKey, String title, String sha256, String htmlBase64) {}
    private static final int MAX_BYTES = 12 * 1024 * 1024;
    private final PersonalLayoutMapper mapper;
    public PersonalLayoutService(PersonalLayoutMapper mapper) { this.mapper = mapper; }

    private static long owner() {
        Long user = SecurityUtils.getUserId();
        if (user == null || user < 1 || SecurityUtils.isAdmin(user)
                || "yumi-materials".equalsIgnoreCase(SecurityUtils.getUsername())) {
            throw new ServiceException("整版原稿须使用本人教师身份", 403);
        }
        return user;
    }
    private static void validateKey(String value) {
        if (value == null || !value.matches("[0-9a-f]{64}")) {
            throw new ServiceException("原稿来源键无效", 400);
        }
    }
    private static String sha(byte[] b) {
        try {
            return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(b));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
    private static ServiceException invalid() {
        return new ServiceException("请提交 12 MiB 以内的完整 UTF-8 HTML 原稿和标题", 400);
    }
    public Edition get(String key) {
        validateKey(key);
        var row = mapper.read(owner(), key);
        if (row == null) { throw new ServiceException("未找到本人的原稿", 404); }
        if (!row.sha256().equals(sha(row.content()))) {
            throw new ServiceException("原稿摘要不一致", 409);
        }
        return new Edition(Long.toString(row.id()), key, row.title(), row.sha256(),
                Base64.getEncoder().encodeToString(row.content()));
    }
    @Transactional
    public Edition put(Request value) {
        long user = owner();
        if (value == null || value.title() == null || value.title().isBlank() || value.title().length() > 300
                || value.htmlBase64() == null || value.htmlBase64().length() > MAX_BYTES / 3 * 4) {
            throw invalid();
        }
        validateKey(value.sourceKey());
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(value.htmlBase64());
            String decoded = StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes))
                    .toString().toLowerCase(Locale.ROOT);
            if (decoded.indexOf("<html") < 0 || decoded.lastIndexOf("</html>") <= decoded.indexOf("<html")) {
                throw invalid();
            }
        } catch (IllegalArgumentException | java.nio.charset.CharacterCodingException e) {
            throw invalid();
        }
        String hash = sha(bytes);
        mapper.put(user, value.sourceKey(), value.title(), hash, bytes);
        var actual = get(value.sourceKey());
        if (!hash.equals(actual.sha256()) || !actual.title().equals(value.title())) {
            throw new ServiceException("同一原稿键已保存其他内容，请按新版本提交", 409);
        }
        return actual;
    }
}
