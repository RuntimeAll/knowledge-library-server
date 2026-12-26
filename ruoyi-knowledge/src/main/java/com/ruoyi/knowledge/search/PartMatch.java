package com.ruoyi.knowledge.search;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import static com.ruoyi.knowledge.search.FindIntent.normalize;

/** Separate the visible question from shared context. Shared introductory text is never a part's goal. */
final class PartMatch {
    enum Group { EXACT, NEAR, PENDING, DROP }
    record Input(String part,int ordinal,String common,String prompt,Integer level,String type,
                 FindEvidence.Facts facts) {}
    record Decision(Group group,String why,int preference,List<FindEvidence.Solution> solutions) {}
    private final FindRequest request;
    private final FindIntent plan;
    private final String alias;

    PartMatch(FindRequest request,FindIntent plan,String alias) {
        this.request=request;
        this.plan=plan;
        this.alias=alias;
    }

    Decision check(Input question) {
        String p=normalize(question.prompt());
        String full=normalize(question.common())+p;
        List<String> missing=new ArrayList<>(), met=new ArrayList<>(), different=new ArrayList<>();
        var paths=new ArrayList<>(question.facts().paths());
        int preference=0;
        boolean checkedPath=false;
        for (var c:plan.conditions()) {
            if ("off".equals(c.mode()) || !plan.applies(c.key(),question.ordinal())) { continue; }
            boolean optional="prefer".equals(c.mode()), exclude="exclude".equals(c.mode());
            if (FindIntent.reasoning(c)) {
                if ("TWO_SOLUTIONS".equals(c.key())) {
                    long total=paths.stream().map(t->t.summary().solutionKey()).distinct().count();
                    if (exclude) {
                        if (total>=2) { return drop(); }
                        missing.add("尚不能证明没有另一种讲法");
                    }
                    if (total<2 && !optional && !exclude) { missing.add(c.label()); }
                    if (total>=2 && optional) { preference++; }
                    continue;
                }
                if (optional) {
                    if (paths.stream().anyMatch(t->uses(t,c.key(),false))) { preference++; }
                } else {
                    checkedPath=true;
                    paths.removeIf(t->uses(t,c.key(),exclude)==exclude);
                }
                continue;
            }

            Boolean actual=matches(c,question,p,full);
            if (optional) {
                if (Boolean.TRUE.equals(actual)) { preference++; }
            } else if (actual==null) { missing.add(c.label()); }
            else if (actual && exclude) { return drop(); }
            else if (!actual && !exclude) { different.add(c.label()); }
            else if (!exclude) { met.add(c.label()); }
        }
        if (checkedPath && paths.isEmpty()) {
            if (!question.facts().paths().isEmpty() || question.facts().withdrawn()) { return drop(); }
            missing.add("本问缺少已核完整讲法");
        }
        if (!different.isEmpty()) {
            boolean close=met.stream().anyMatch(k->!List.of("使用圆规","填空题").contains(k)
                    && !k.contains("难度") && !k.endsWith("年级"));
            if (close && !plan.separate()) {
                return new Decision(Group.NEAR,"不符合「"+String.join("、",different)+"」",0,List.of());
            }
            return drop();
        }
        if (!missing.isEmpty()) {
            return new Decision(Group.PENDING,"待核 · "+String.join("、",missing),0,List.of());
        }
        if (plan.conditions().stream().anyMatch(c->"TWO_SOLUTIONS".equals(c.key()) && "must".equals(c.mode()))
                && paths.stream().map(t->t.summary().solutionKey()).distinct().count()<2) {
            return new Decision(Group.PENDING,"尚无两套独立且符合要求的讲法",0,List.of());
        }
        String reason=met.isEmpty() ? "已核本次筛选条件" : "本问符合「"+String.join("、",met)+"」";
        if (checkedPath) { reason+="，讲法已核到同一份解答"; }
        return new Decision(Group.EXACT,reason,preference,paths.stream().map(FindEvidence.Path::summary).toList());
    }

    private static Decision drop() { return new Decision(Group.DROP,"",0,List.of()); }

    private Boolean matches(FindIntent.Condition c, Input q,String p,String full) {
        boolean order=p.matches(".*(从短到长|从长到短|排序|按长短|由短到长|由长到短).*");
        return switch(c.key()) {
            case "COMPASS" -> full.contains("圆规");
            case "SORT" -> order;
            case "ASC" -> p.matches(".*[从由]短到长.*");
            case "DESC" -> p.matches(".*[从由]长到短.*");
            case "LENGTH" -> p.matches(".*(哪条.*[长短]|谁.*更长|比长短|比较.*长度|比较.*长短|从短到长|从长到短|哪根.*[长短]|由短到长|由长到短).*")
                    || order && full.contains("线段");
            case "SORT_THREE" -> order && (full.matches(".*[三3]条.*") || segmentCount(p)==3);
            case "FOUR" -> full.matches(".*[四4]条线段.*") || segmentCount(p)==4;
            case "DIRECTION" -> p.matches(".*(方向|横放|竖放|转动|旋转).*(长|变).*");
            case "FIXED" -> p.matches(".*(保持.*不变|什么.*不变|开口不变).*");
            case "OPEN" -> (p.contains("开口") || full.contains("圆规") && p.contains("保持")) && !order;
            case "CHANGED" -> p.matches(".*开口.*(变大|变小|改变).*");
            case "SHOP" -> full.matches(".*(商店|购物|超市|买|卖|单价|售价).*");
            case "MEAN" -> p.matches(".*(平均数|平均每|平均是|平均有).*");
            case "EQUALIZE" -> full.matches(".*(移|转给|送给|给|拿出).*") && p.matches(".*(相同|同样多|一样多|相等).*");
            case "THERMOMETER" -> full.contains("温度计") && p.matches(".*(示数|读出|读数|温度是).*")
                    && !full.matches(".*(刻度不均|换算|标定|不准|实际温度).*");
            case "FILL" -> p.matches(".*(__|\\(\\)|填空).*") || q.part().isEmpty() && "FILL".equals(q.type());
            case "GRADE" -> true; // Every NORMAL candidate query applies this textbook constraint.
            case "LITERAL" -> p.contains(c.label()) || normalize(q.common()).contains(c.label());
            case "LEVELS" -> q.level()==null?null:request.levels().contains(q.level());
            case "POINT_ALIAS" -> hasPoints(q, List.of(Long.valueOf(alias.substring(3))));
            case "POINTS" -> hasPoints(q,request.points());
            default -> {
                if (c.key().startsWith("TERM_")) {
                    String common=normalize(q.common());
                    // An action in a neighbouring question or only in the common material is not this part's goal.
                    yield switch(c.label()) {
                        case "画钟面" -> p.matches(".*画.*(钟面|时针|分针|指针).*")
                                || p.contains("画") && common.contains("钟面") && p.contains("时间");
                        case "找规律" -> p.contains("规律") && p.matches(".*(找|按|填|观察|接着|补).*");
                        case "两次替换" -> p.matches(".*(两|2)次(替换|代换).*");
                        default -> p.contains(c.label()) || common.contains(c.label());
                    };
                }
                if (c.key().startsWith("TYPE_") && q.type()!=null) { yield q.type().equals(c.key().substring(5)); }
                yield c.key().startsWith("LEVEL_") && q.level()!=null
                        ? Objects.equals(q.level(),Integer.valueOf(c.key().substring(6))) : null;
            }
        };
    }

    private Boolean hasPoints(Input input,List<Long> required) {
        var points=input.facts().points();
        if (points.isEmpty()) { return null; }
        return "ANY".equals(request.filters().get("knowledgePointMatch"))
                ? required.stream().anyMatch(points::contains) : points.containsAll(required);
    }

    private boolean uses(FindEvidence.Path path,String key,boolean exclude) {
        for (var m:path.summary().methodEvidence()) {
            boolean main="MAIN".equals(m.role());
            if ("METHOD_CODE".equals(key)) {
                if (m.code().equals(request.method()) && m.role().equals(request.filters().getOrDefault("methodRole",m.role()))) {
                    return true;
                }
                continue;
            }
            if (plan.primary() && !exclude && !main) { continue; }
            if ("METHOD_ALIAS".equals(key)) {
                if (("METHOD:"+m.methodId()).equals(alias)) { return true; }
                continue;
            }
            if ("CHECK".equals(key) && !main) { continue; }
            String evidence=normalize(m.name()+(exclude?path.steps():""))
                    .replaceAll("(不用|不画|不要使用|不使用|无需|不列|不需要)(公共比较线|直尺|方程)","");
            if (switch(key) {
                case "PAIR" -> evidence.matches(".*(逐对|两两比较).*");
                case "COMMON_LINE" -> evidence.contains("公共比较线");
                case "CHECK" -> evidence.contains("验算");
                case "RULER" -> evidence.contains("直尺");
                case "EQUATION" -> evidence.contains("方程");
                case "TRANSFER" -> evidence.matches(".*圆规.*(转移|移取).*");
                default -> false;
            }) { return true; }
        }
        return false;
    }
    private static long segmentCount(String prompt) {
        return PatternHolder.SEGMENT.matcher(prompt).results().map(java.util.regex.MatchResult::group).distinct().count();
    }
    private static final class PatternHolder {
        static final java.util.regex.Pattern SEGMENT=java.util.regex.Pattern.compile("(?<![a-z])[a-z]{2}(?![a-z])");
    }
}
