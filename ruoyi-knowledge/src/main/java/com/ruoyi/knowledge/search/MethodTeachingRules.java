package com.ruoyi.knowledge.search;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/** A verified title or a reviewed equivalence, never the grade of an example question. */
final class MethodTeachingRules {
    record Term(long id, int version, String subject, String code, String name) {}
    record Place(long book, long bookVersion, long node, long nodeVersion, String subject,
                 String title, Long kp, Long kpVersion, String point) {}
    record Link(Term term, Place place, String evidence) {}
    private static final Pattern NUMBER = Pattern.compile(
            "^(?:第[零一二三四五六七八九十百0-9]+(?:章|单元|节)|[0-9]+(?:[.][0-9]+)*(?=\\s))\\s*");
    // References use teaching content, not database IDs. A changed definition must earn its own match.
    private static final Map<String,List<String>> EQUIVALENT = Map.ofEntries(
        Map.entry("MATH_BISECTOR:角平分线法", List.of("角平分线", "角的平分线")),
        Map.entry("MATH_LINEAR_EQUATION:一元一次方程法", List.of("解一元一次方程", "一元一次方程的解法", "一元一次方程的应用", "实际问题与一元一次方程")),
        Map.entry("MATH_STRAIGHT:平角相减法", List.of("角的和、差、倍、分运算")),
        Map.entry("MATH_ANGLE_ADD:角的和差法", List.of("角的和差","角的和、差、倍、分运算")),
        Map.entry("MATH_MODULUS:绝对值法", List.of("绝对值", "绝对值的几何性")),
        Map.entry("MATH_MOTION:匀速行程公式法", List.of("速度、时间和路程(乘法模型)", "乘法模型——行程问题")),
        Map.entry("MATH_TRANSLATE:起点加位移法", List.of("数轴上点的移动")),
        Map.entry("MATH_AXIS_DISTANCE:数轴两点距离法", List.of("数轴上点的距离")),
        Map.entry("MATH_SUM_DIFF:和差法", List.of("和差问题其一:基础型", "和差问题其二:进阶型")),
        Map.entry("MATH_AXIS_ORDER:数轴位置比较法", List.of("数轴上有理数大小比较")),
        Map.entry("MATH_SYMMETRY:数轴对称法", List.of("数轴的中点和对称")),
        Map.entry("MATH_MEAN:求算术平均数", List.of("平均数", "算术平均数", "平均数与方差")),
        Map.entry("MATH_MIDPOINT:中点平均法", List.of("数轴的中点和对称")),
        Map.entry("MATH_PERCENT_BASE:百分数逆推法", List.of("已知比一个数多(少)百分之几是多少求这个数")),
        Map.entry("MATH_LENGTH_RATIO:线段和差倍数法", List.of("线段和差倍分", "线段的和、差、倍、分问题"))
    );
    static String normalize(String label) {
        return Normalizer.normalize(label, Normalizer.Form.NFKC).strip().replaceAll("\\s+", "");
    }
    static String chapter(String raw) {
        return normalize(NUMBER.matcher(Normalizer.normalize(raw, Normalizer.Form.NFKC).strip()).replaceFirst(""));
    }

    static final class Catalog {
        private final Map<String, List<Place>> byLabel = new HashMap<>();
        void add(Place p) {
            String key = p.kp == null ? chapter(p.title) : normalize(p.point);
            byLabel.computeIfAbsent(key, k -> new ArrayList<>()).add(p);
        }

        List<Link> match(Term term) {
            String name = normalize(term.name);
            if (name.length() < 2) { return List.of(); }
            Set<String> keys = new LinkedHashSet<>();
            keys.add(name);
            // Newly verified terms can match full chapter/point titles without a per-method maintenance step.
            if (!EQUIVALENT.containsKey(term.code + ":" + name) && name.endsWith("法") && name.length() >= 5) { keys.add(name.substring(0, name.length()-1)); }
            if ("MATH".equals(term.subject) && term.version == 1) {
                keys.addAll(EQUIVALENT.getOrDefault(term.code + ":" + name, List.of()));
            }
            // Keep an exact chapter over indirect point evidence at the same location.
            Map<Long,Link> selected = new TreeMap<>();
            for (String key : keys) {
                for (Place p : byLabel.getOrDefault(key, List.of())) {
                    if (!term.subject.equals(p.subject)) { continue; }
                    String source = (p.kp == null ? "CHAPTER:" : "POINT:") + key;
                    selected.merge(p.node, new Link(term,p,source),
                            (old,next) -> old.place.kp == null ? old : next);
                }
            }
            return List.copyOf(selected.values());
        }
    }
}
