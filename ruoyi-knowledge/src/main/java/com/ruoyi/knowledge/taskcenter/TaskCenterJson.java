package com.ruoyi.knowledge.taskcenter;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.alibaba.fastjson2.JSONWriter;
import com.ruoyi.common.exception.ServiceException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/** C14N_V1 shared with the outbound Mac protocol; explicit nulls are significant. */
public final class TaskCenterJson {
    private static final long MAX_INTEGER = 9007199254740991L;
    private TaskCenterJson() { }
    public static void check(boolean ok, String message, int code) {
        if (!ok) { throw new ServiceException(message, code); }
    }
    public static String id() { return UUID.randomUUID().toString(); }
    public static String canonical(Object value) {
        Object tree = JSON.parse(JSON.toJSONString(value, JSONWriter.Feature.WriteNulls));
        return JSON.toJSONString(sorted(tree), JSONWriter.Feature.WriteNulls);
    }
    private static Object sorted(Object value) {
        if (value instanceof Map<?, ?> object) {
            var result = new TreeMap<String, Object>(Comparator.comparing(s -> s, TaskCenterJson::compareCodePoints));
            object.forEach((key, item) -> { validateString(String.valueOf(key)); result.put(String.valueOf(key), sorted(item)); });
            return result;
        }
        if (value instanceof List<?> list) { return list.stream().map(TaskCenterJson::sorted).toList(); }
        if (value instanceof Number number) {
            var decimal = new java.math.BigDecimal(number.toString());
            try { long n = decimal.longValueExact(); check(n >= -MAX_INTEGER && n <= MAX_INTEGER, "数值超出安全整数范围", 400); return n; }
            catch (ArithmeticException ex) { throw new ServiceException("精确小数请使用字符串", 400); }
        }
        if (value instanceof String text) { validateString(text); }
        return value;
    }
    private static int compareCodePoints(String a, String b) {
        var x = a.codePoints().toArray(); var y = b.codePoints().toArray();
        for (int i = 0; i < Math.min(x.length, y.length); i++) { if (x[i] != y[i]) { return Integer.compare(x[i], y[i]); } }
        return Integer.compare(x.length, y.length);
    }
    private static void validateString(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isHighSurrogate(c)) { check(i + 1 < text.length() && Character.isLowSurrogate(text.charAt(++i)), "字符串码位无效", 400); }
            else { check(!Character.isLowSurrogate(c), "字符串码位无效", 400); }
        }
    }
    public static String hash(Object value) { return hashText(canonical(value)); }
    public static String hashText(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }
    public static JSONObject object(String value) { return value == null ? null : JSON.parseObject(value); }
    public static JSONArray array(String value) { return value == null ? new JSONArray() : JSON.parseArray(value); }
    public static <T> T read(String value, Class<T> type) { return JSON.parseObject(value, type); }
    public static JSONObject input(JSONObject spec, JSONArray feedback, TaskCenterRows.Result result) {
        JSONObject basis = result == null ? null : JSONObject.of("resultId", result.id, "resultVersion", result.resultVersion, "manifestHash", result.manifestHash);
        return JSONObject.of("spec", spec, "feedbackSnapshot", feedback, "basedOnResult", basis);
    }
    public static String key(String value) {
        check(value != null && value.matches("[A-Za-z0-9_.:-]{1,128}"), "操作键格式无效", 400); return value;
    }
    public static long number(String value) {
        try { return Long.parseLong(value); }
        catch (RuntimeException ex) { throw new ServiceException("版本或ID无效", 400); }
    }
}
