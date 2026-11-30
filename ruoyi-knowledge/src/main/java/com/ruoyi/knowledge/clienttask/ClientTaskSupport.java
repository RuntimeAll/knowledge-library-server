package com.ruoyi.knowledge.clienttask;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.common.exception.ServiceException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

final class ClientTaskSupport {
    private ClientTaskSupport() { }
    static void check(boolean condition, String message, int code) {
        if (!condition) { throw new ServiceException(message, code); }
    }
    static String id() { return UUID.randomUUID().toString(); }
    static long numeric(String value) {
        try { long id = Long.parseLong(value); check(id > 0, "业务ID无效", 400); return id; }
        catch (NumberFormatException ex) { throw new ServiceException("业务ID无效", 400); }
    }
    static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }
    static String canonical(Object value) { return JSON.toJSONString(sorted(JSON.toJSON(value))); }
    private static Object sorted(Object value) {
        if (value instanceof Map<?, ?> map) {
            var result = new TreeMap<String, Object>();
            map.forEach((key, item) -> result.put(String.valueOf(key), sorted(item))); return result;
        }
        if (value instanceof java.util.List<?> list) { return list.stream().map(ClientTaskSupport::sorted).toList(); }
        return value;
    }
    static ClientTaskModels.Config config(String json) { return JSON.parseObject(json, ClientTaskModels.Config.class); }
    static JSONObject object(String json) { return JSON.parseObject(json); }
}
