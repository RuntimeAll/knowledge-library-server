package com.ruoyi.knowledge.service.impl;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.dto.KbQuestionQuery;

import java.text.Normalizer;
import java.util.regex.Pattern;

/** 录题查重专用片段。纯文本命中只产生候选，不改变原始题干、版本或可用资格。 */
final class PureStem {
    static final String MODE = "PURE_STEM";
    private static final int MAX_LENGTH = 200;
    private static final Pattern NUMBER = Pattern.compile(
            "^\\s*(?:第\\s*[0-9]{1,4}\\s*题[、.:]?|[0-9]{1,4}(?:[、)]|\\.(?![0-9]))"
                    + "|[(（][0-9]{1,4}[)）]|[一二三四五六七八九十]+、)\\s*",
            Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern TITLE = Pattern.compile(
            "^\\s*(?:(?:单项|多项|单|多)?选择题|填空题|判断题|计算题|简答题|解答题|应用题|实验题)[、.:]?\\s*",
            Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern NON_TEXT = Pattern.compile("[^\\p{L}\\p{N}]+");

    private PureStem() {}

    static void prepare(KbQuestionQuery query) {
        if (!MODE.equals(query.getMatchMode())) {
            return;
        }
        if (!"MAINTENANCE".equals(query.getPurpose())) {
            throw new ServiceException("PURE_STEM仅支持MAINTENANCE用途", 400);
        }
        String key = keyOf(query.getQuery());
        if (key.isEmpty() || key.codePointCount(0, key.length()) > MAX_LENGTH) {
            throw new ServiceException("纯题干检索需1至200个字母或数字（含汉字）", 400);
        }
        query.setQuery(key);
    }

    private static String keyOf(String value) {
        if (value == null) {
            return "";
        }
        // Match the V2 writer's NFC and ASCII width folding. Preserve decimal digits even in 1.3.
        StringBuilder folded = new StringBuilder();
        Normalizer.normalize(value, Normalizer.Form.NFC).codePoints().forEach(cp ->
                folded.appendCodePoint(cp >= '！' && cp <= '～' ? cp - 0xFEE0 : cp));
        String text = NUMBER.matcher(folded).replaceFirst("");
        text = TITLE.matcher(text).replaceFirst("");
        text = NUMBER.matcher(text).replaceFirst("");
        return NON_TEXT.matcher(text).replaceAll("");
    }
}
