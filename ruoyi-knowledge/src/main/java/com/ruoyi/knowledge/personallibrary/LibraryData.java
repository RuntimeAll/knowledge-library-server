package com.ruoyi.knowledge.personallibrary;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Row;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Write;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

final class LibraryData {
    private LibraryData() {}

    static final JsonMapper JSON = JsonMapper.builder()
            .disable(tools.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

    static String payload(Row entry) {
        ObjectNode obj = JSON.valueToTree(entry);
        obj.put("_trashGroup",entry.trashGroup);
        return obj.toString();
    }

    static <T extends Row> T read(String json, Class<T> type) {
        JsonNode node = JSON.readTree(json);
        T result = JSON.treeToValue(node,type);
        result.trashGroup = node.path("_trashGroup").asString(null);
        return result;
    }

    static String text(String input, String label, int limit) {
        check(input!=null,"缺少 "+label,400);
        String result = input.strip();
        check(!result.isEmpty() && result.length()<=limit && result.codePoints().noneMatch(Character::isISOControl),
                label+" 不正确",400);
        return result;
    }

    static String id(String input) {
        String value = text(input,"标识",128);
        check(value.equals(input), "标识包含空白", 400);
        check(value.matches("[A-Za-z0-9_.:-]+") && !value.equals(".") && !value.equals(".."),"标识不正确",400);
        return value;
    }

    static String optional(String value) { return value==null?null:id(value); }

    static long number(String value) {
        check(value!=null && value.matches("0|[1-9][0-9]{0,18}"),"数字格式错误",400);
        try { return Long.parseLong(value); }
        catch (NumberFormatException e) { throw new ServiceException("数字过大",400); }
    }

    static String oneOf(String value, String... choices) {
        check(value!=null && Arrays.asList(choices).contains(value),"不支持的字段取值",400);
        return value;
    }

    static String type(String value) { return oneOf(value,"讲义","练习","试卷","笔记","其他"); }

    static void check(boolean ok, String msg, int code) {
        if (!ok) { throw new ServiceException(msg,code); }
    }

    static String uuid() { return UUID.randomUUID().toString(); }

    static MessageDigest digest() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    static String sha(byte[] bytes) { return HexFormat.of().formatHex(digest().digest(bytes)); }

    static String fingerprint(String path, Write request) {
        String value = JSON.writeValueAsString(request);
        check(value.getBytes(StandardCharsets.UTF_8).length<=512*1024,"元数据过大",413);
        return sha((path+"/"+request.presence()+"\n"+value).getBytes(StandardCharsets.UTF_8));
    }
}
