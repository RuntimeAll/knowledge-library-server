package com.ruoyi.knowledge.solution;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class TeachingRulesTest {
    private static final String JOINED = "第二小组有 4 名同学，一次语文考试中，他们的平均分是80分。"
            + "后来阿杰加入了这个小组，现在的平均分比原来提高了2分。阿杰得了多少分？";
    private static final String ENDPOINT = "有6个数排成一排，它们的平均数是11。如果前5个数的平均数是10，"
            + "后5个数的平均数是12，那么第1个和第6个数的平均数是多少？";
    private static final String PAIRS = "有甲、乙、丙3个数，已知甲、乙的平均数是4，乙、丙的平均数是5，"
            + "甲、丙的平均数是6。甲、乙、丙各是多少？";

    private static JSONObject solve(String method, String answer, String unit, String... steps) {
        JSONObject out = new JSONObject();
        out.put("method", method);
        out.put("answer", answer);
        out.put("unit", unit);
        out.put("steps", new JSONArray(Arrays.asList(steps)));
        out.put("status", "VERIFIED");
        return out;
    }

    private static JSONObject pair(JSONObject first, JSONObject second) {
        first.put("verification", second);
        return first;
    }

    private static JSONObject joined() {
        return pair(solve("总分差法", "90", "分", "80×4=320", "82×5=410", "410−320=90"),
                solve("总和相减法", "90", "分", "原班80×4＝320。", "现在82×5＝410。", "新同学410－320＝90分。"));
    }

    @Test
    void addedMemberUsesTheNumericDifferenceAndRejectsOtherPopulationChanges() {
        JSONObject part = joined();
        TeachingRules.Decision result = TeachingRules.decideDraft(JOINED, part);
        assertEquals("MATH_TOTAL_DIFF", result.code());
        assertEquals("s3", result.stepRef());
        assertNull(TeachingRules.decideDraft(JOINED.replace("这个小组", "这个小组，同时有同学退出"), part));
        assertNull(TeachingRules.decideDraft(JOINED.replace("阿杰", "两人"), part));
        assertNull(TeachingRules.decideDraft(JOINED.replace("提高了2", "提高了3"), part));
        assertNull(TeachingRules.decideDraft(JOINED.replace("提高", "降低"), part));
    }

    @Test
    void twoIncorrectOrIncompleteSolutionsNeverProveTheDefinition() {
        JSONObject part = joined();
        part.put("answer", "91");
        part.getJSONObject("verification").put("answer", "91");
        assertNull(TeachingRules.decideDraft(JOINED, part));
        for (String equation : new String[] {"410-320=900", "1410-320=90", "错误算式410-320=90", "80+10=90"}) {
            part = joined();
            part.getJSONObject("verification").getJSONArray("steps").set(2, equation);
            assertNull(TeachingRules.decideDraft(JOINED, part));
        }
        part = joined();
        part.getJSONObject("verification").put("unit", "人");
        assertNull(TeachingRules.decideDraft(JOINED, part));
    }

    @Test
    void bothEndPointsMustBeRecoveredEvenThoughOnlyOneStepIsIndexed() {
        JSONObject part = pair(solve("两端法", "11", "", "11×6=66", "66−12×5=6", "66−10×5=16", "（6＋16）÷2＝11"),
                solve("总和相减法", "11", "", "11×6=66", "66−50=16", "66−60=6", "(6+16)÷2=11"));
        TeachingRules.Decision result = TeachingRules.decideDraft(ENDPOINT, part);
        assertEquals("MATH_TOTAL_DIFF", result.code());
        assertEquals("s2", result.stepRef());
        assertNull(TeachingRules.decideDraft(ENDPOINT.replace("前5个", "前4个"), part));
        assertNull(TeachingRules.decideDraft(ENDPOINT.replace("第6个", "第5个"), part));
        part.getJSONArray("steps").remove(2);
        assertNull(TeachingRules.decideDraft(ENDPOINT, part));
    }

    @Test
    void countedTwiceRequiresTheThreeDistinctPairsAndAllReconstructedAnswers() {
        String answer = "甲是5，乙是3，丙是7。";
        JSONObject part = pair(solve("两两求和", answer, "", "4×2=8，5×2=10，6×2=12。",
                        "每数计两次，(8+10+12)÷2=15", "15−10=5，15−12=3，15−8=7"),
                solve("合计", answer, "", "2×4=8，2×5=10，2×6=12。", "三个数都出现两次，（8＋10＋12）÷2＝15",
                        "甲为15-10=5，乙为15-12=3，丙为15-8=7。"));
        TeachingRules.Decision result = TeachingRules.decideDraft(PAIRS, part);
        assertEquals("MATH_REPEAT_COUNT", result.code());
        assertEquals("s2", result.stepRef());
        assertNull(TeachingRules.decideDraft(PAIRS.replace("甲、丙的", "甲、乙的"), part));
        assertNull(TeachingRules.decideDraft(PAIRS.replace("是6", "是7"), part));
        part.getJSONArray("steps").remove(2);
        assertNull(TeachingRules.decideDraft(PAIRS, part));
    }

    @Test
    void aPreviouslyApprovedComparisonAllowsAttributionButDoesNotProveDrafts() {
        String stem = "某商品按成本的120%出售，获利10元，求成本。";
        JSONObject part = pair(solve("百分数逆推法", "50", "元", "设成本为x元。", "进价为10÷(120%−100%)=50"),
                solve("列方程法", "50", "元", "成本设为x元，120%x-x=10，解得x=50"));
        part.put("status", "NEEDS_REVIEW");
        TeachingRules.Decision result = TeachingRules.decide(stem, part);
        assertEquals("MATH_PERCENT_BASE", result.code());
        assertEquals("s2", result.stepRef());
        assertNull(TeachingRules.decideDraft(stem, part));
        part.put("status", "VERIFIED");
        assertNull(TeachingRules.decideDraft(stem, part));
        part.put("method", "不使用百分数逆推法");
        assertNull(TeachingRules.decide(stem, part));
        part.put("method", "百分数逆推法");
        part.put("uncertainty", "条件模糊");
        assertNull(TeachingRules.decide(stem, part));
    }

    @Test
    void linkTheDistributionStepAndNotThePreliminaryDivision() {
        JSONObject part = pair(solve("按比例分配法", "6", "本", "甲乙原来的书本数之比为18÷6=3。",
                        "乙分得24÷(3+1)=6本。"),
                solve("和倍问题", "6", "本", "甲的份数是乙的3倍，总份数为3+1=4，24÷4=6。"));
        TeachingRules.Decision result = TeachingRules.decide("18本与6本，保持原比再分24本，乙分几本？", part);
        assertEquals("MATH_RATIO", result.code());
        assertEquals("s2", result.stepRef());
    }

    @Test
    void doNotTreatQuadraticWorkAsLinearEvenWithAMisleadingMethod() {
        JSONObject part = pair(solve("列一元一次方程", "2", "", "设边长为x。", "3x+x²=10，解得x=2。"),
                solve("代入", "2", "", "代入x=2，3×2+4=10。"));
        assertNull(TeachingRules.decide("正方形面积加边长三倍等于10，求边长。", part));
    }

    @Test
    void aNameAnUnrelatedCheckOrMissingStepsDoesNotCount() {
        String stem = "已知两个角，求第三个角。";
        JSONObject part = pair(solve("角平分线法", "35", "度", "用角平分线法。"),
                solve("角度计算", "35", "度", "70÷2=35"));
        assertNull(TeachingRules.decide(stem, part));
        part.put("steps", new JSONArray(Arrays.asList("角平分线，70÷2=35")));
        part.getJSONObject("verification").put("steps", new JSONArray(Arrays.asList("13+22=35")));
        assertNull(TeachingRules.decide(stem, part));
        part.remove("verification");
        assertNull(TeachingRules.decide(stem, part));
        assertNull(TeachingRules.decideDraft(stem, part));
    }
}
