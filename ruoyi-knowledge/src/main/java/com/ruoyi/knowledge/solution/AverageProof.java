package com.ruoyi.knowledge.solution;

import com.ruoyi.knowledge.solution.TeachingRules.Decision;
import com.ruoyi.knowledge.solution.TeachingRules.Work;
import java.math.BigDecimal;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Closed families for which the independent rule can reconstruct every operand from the stem. */
final class AverageProof {
    private static final String POSITIVE = "([1-9][0-9]{0,5})";
    private static final String VALUE = "([0-9]{1,8}(?:[.][0-9]{1,5})?)";
    private static final Pattern JOIN = Pattern.compile(
            "(?:第[一二三四五六七八九十0-9]{1,5})?小组有" + POSITIVE
            + "名同学,(?:一次[\\p{IsHan}]{1,5}考试中,)?他们的平均分是" + VALUE
            + "分。后来([\\p{IsHan}]{2,4})加入了这个小组,现在的平均分比原来提高了" + VALUE
            + "分。\\3得了多少分[?。]?");
    private static final Pattern ENDS = Pattern.compile("有" + POSITIVE + "个数排成一排,它们的平均数是" + VALUE
            + "。如果前" + POSITIVE + "个数的平均数是" + VALUE + ",后" + POSITIVE + "个数的平均数是" + VALUE
            + ",那么第1个和第" + POSITIVE + "个数的平均数是多少[?。]?");
    private static final Pattern PAIRS = Pattern.compile("有甲、乙、丙3个数,已知甲、乙的平均数是" + VALUE
            + ",乙、丙的平均数是" + VALUE + ",甲、丙的平均数是" + VALUE + "。甲、乙、丙各是多少[?。]?");
    private static final Pattern PLURAL = Pattern.compile("[两俩几多和及与们]|大家|全体|一群|一起|数名");
    private static final Pattern NEGATIVE = Pattern.compile("错误|不对|有误|不能|不应|不可能|未用|并非|不是|不得");
    private static final BigDecimal TWO = BigDecimal.valueOf(2);

    private AverageProof() { }

    static Decision check(String stem, Work first, Work second) {
        if (!first.answer().equals(second.answer()) || !first.unit().equals(second.unit())
                || NEGATIVE.matcher(first.text()).find() || NEGATIVE.matcher(second.text()).find()) { return null; }
        Matcher join = JOIN.matcher(stem);
        if (join.matches()) { return added(join, first, second); }
        Matcher ends = ENDS.matcher(stem);
        if (ends.matches()) { return endpoints(ends, first, second); }
        Matcher pairs = PAIRS.matcher(stem);
        return pairs.matches() ? repeated(pairs, first, second) : null;
    }

    private static String n(BigDecimal value) { return value.stripTrailingZeros().toPlainString(); }
    private static BigDecimal number(Matcher m, int group) { return new BigDecimal(m.group(group)); }

    private static int position(Work work, String... equations) {
        for (int i = 0; i < work.steps().size(); i++) {
            String step = work.steps().get(i);
            for (String equation : equations) {
                int start = step.indexOf(equation);
                if (start < 0) { continue; }
                int end = start + equation.length();
                if (start > 0 && numeric(step.charAt(start - 1))) { continue; }
                if (end == step.length() || !numeric(step.charAt(end))) { return i + 1; }
            }
        }
        return 0;
    }

    private static boolean numeric(char c) { return Character.isDigit(c) || ".-+×÷*/".indexOf(c) >= 0; }

    private static int shared(Work first, Work second, String... equations) {
        return position(second, equations) > 0 ? position(first, equations) : 0;
    }

    private static Decision difference(int at) {
        if (at == 0) { return null; }
        return new Decision("MATH_TOTAL_DIFF", "总量差法",
                "已知两个群体的数量和平均数，且一个群体包含另一个群体。",
                "用平均数乘以对应数量得到各自总量，再相减得到增减部分的总量。",
                "若同时有人加入和退出，差值只能表示净变化，不能直接作为加入者的总量。", "s" + at);
    }

    private static Decision added(Matcher m, Work a, Work b) {
        BigDecimal count = number(m, 1);
        BigDecimal average = number(m, 2);
        BigDecimal rise = number(m, 4);
        BigDecimal before = count.multiply(average);
        BigDecimal now = average.add(rise);
        BigDecimal total = count.add(BigDecimal.ONE).multiply(now);
        BigDecimal answer = total.subtract(before);
        if (PLURAL.matcher(m.group(3)).find() || rise.signum() <= 0
                || !a.unit().equals("分") || !a.answer().equals(n(answer))) { return null; }
        if (shared(a, b, n(average) + "×" + n(count) + "=" + n(before)) == 0
                || shared(a, b, n(now) + "×" + n(count.add(BigDecimal.ONE)) + "=" + n(total)) == 0) { return null; }
        return difference(shared(a, b, n(total) + "-" + n(before) + "=" + n(answer)));
    }

    private static int subtract(Work a, Work b, BigDecimal total, BigDecimal avg, int k) {
        BigDecimal sub = avg.multiply(BigDecimal.valueOf(k));
        String left = n(total) + "-";
        String right = "=" + n(total.subtract(sub));
        return shared(a, b, left + n(avg) + "×" + k + right, left + n(sub) + right);
    }

    private static Decision endpoints(Matcher m, Work a, Work b) {
        int size = Integer.parseInt(m.group(1));
        if (size < 3 || size != Integer.parseInt(m.group(7)) || size - 1 != Integer.parseInt(m.group(3))
                || size - 1 != Integer.parseInt(m.group(5)) || !a.unit().isEmpty()) { return null; }
        BigDecimal total = number(m, 2).multiply(BigDecimal.valueOf(size));
        BigDecimal front = number(m, 4);
        BigDecimal back = number(m, 6);
        int k = size - 1;
        BigDecimal end1 = total.subtract(back.multiply(BigDecimal.valueOf(k)));
        BigDecimal end2 = total.subtract(front.multiply(BigDecimal.valueOf(k)));
        BigDecimal answer = end1.add(end2).divide(TWO);
        if (!a.answer().equals(n(answer)) || shared(a, b, n(number(m, 2)) + "×" + size + "=" + n(total)) == 0
                || shared(a, b, "(" + n(end1) + "+" + n(end2) + ")÷2=" + n(answer)) == 0
                || subtract(a, b, total, front, k) == 0) { return null; }
        return difference(subtract(a, b, total, back, k));
    }

    private static Decision repeated(Matcher m, Work a, Work b) {
        BigDecimal xy = number(m, 1).multiply(TWO);
        BigDecimal yz = number(m, 2).multiply(TWO);
        BigDecimal xz = number(m, 3).multiply(TWO);
        BigDecimal total = xy.add(yz).add(xz).divide(TWO);
        String answer = "甲是" + n(total.subtract(yz)) + ",乙是" + n(total.subtract(xz))
                + ",丙是" + n(total.subtract(xy)) + "。";
        if (!a.answer().equals(answer) || !a.unit().isEmpty()) { return null; }
        for (BigDecimal pair : new BigDecimal[] {xy, yz, xz}) {
            String average = n(pair.divide(TWO));
            if (shared(a, b, average + "×2=" + n(pair), "2×" + average + "=" + n(pair)) == 0
                    || shared(a, b, n(total) + "-" + n(pair) + "=" + n(total.subtract(pair))) == 0) { return null; }
        }
        int step = shared(a, b, "(" + n(xy) + "+" + n(yz) + "+" + n(xz) + ")÷2=" + n(total));
        if (step == 0 || !a.text().contains("两次") || !b.text().contains("两次")) { return null; }
        return new Decision("MATH_REPEAT_COUNT", "重复计数法",
                "若干组的和已知，每个对象在各组中总共出现相同次数。",
                "把各组的和相加，再除以每个对象被计入的次数，必要时用总量反求缺项。",
                "各对象的出现次数不相同时，不能直接除以统一次数。", "s" + step);
    }
}
