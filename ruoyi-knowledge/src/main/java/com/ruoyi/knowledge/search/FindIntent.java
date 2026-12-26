package com.ruoyi.knowledge.search;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static com.ruoyi.knowledge.search.FindRequest.verify;

/** Only explicit constraints affect eligibility. Unresolved phrases require a review. */
final class FindIntent {
    record Condition(String key,String label,String mode,String origin) {}
    private static final String NUMBER = "([一二两三四五六七八九十]|[0-9]{1,3})";
    private static final Pattern GRADE=Pattern.compile("^(?:小学)?([一二三四五六1-6])年级\\s+");
    private static final Pattern REFERENCE_QUESTION = Pattern.compile("(?:这道|这题|上次|原题|母题|参考题|昨天)(?:题目?|的|那道)*第"+NUMBER+"问");
    private static final Pattern QUANTITY = Pattern.compile("(?<![0-9一二三四五六七八九十])"+NUMBER+"\\s*(?:道|题)");
    private static final Pattern LEVEL = Pattern.compile("第?"+NUMBER+"档");
    private static final Pattern NEG = Pattern.compile("不(?:要|能|许|用|讲|考|问|含|出现|画|列|得|使用)|别|排除|禁止|避免|去掉");
    private static final Set<String> REASONING = Set.of("PAIR","COMMON_LINE","RULER","EQUATION",
            "TRANSFER","CHECK","TWO_SOLUTIONS","METHOD_CODE","METHOD_ALIAS");
    private final Map<String,Condition> rules = new LinkedHashMap<>();
    private final List<String> keywords = new ArrayList<>();
    private String unresolved;
    private boolean separate;
    private int position;
    private final Map<String,Set<Integer>> applies=new LinkedHashMap<>();
    private static final Map<String,String> TYPES=Map.of("选择题","CHOICE","解答题","SOLVING","计算题","CALCULATION",
            "应用题","APPLICATION","探究题","INQUIRY");
    private boolean primary;
    private String grade;

    static String normalize(String raw) {
        return Normalizer.normalize(raw,Normalizer.Form.NFKC).toLowerCase(java.util.Locale.ROOT)
                .replaceAll("\\s+","");
    }
    private static int number(String raw) {
        return raw.matches("[0-9]+") ? Integer.parseInt(raw) : "一二三四五六七八九十".indexOf(raw.replace("两","二"))+1;
    }
    static int requestedPart(String text) {
        var found=REFERENCE_QUESTION.matcher(normalize(text));
        if (!found.find()) {
            if (normalize(text).matches(".*第[一1]问.*第[二2]问.*")) { return 0; }
            found=Pattern.compile("第"+NUMBER+"问").matcher(normalize(text));
            if (!found.find()) { return 0; }
        }
        int ordinal=number(found.group(1));
        verify(ordinal>0 && ordinal<=64,"原题问序无效");
        return ordinal;
    }
    static int quantity(String text) {
        var match = QUANTITY.matcher(text);
        if (match.find()) { return FindRequest.count(number(match.group(1))); }
        verify(!text.matches(".*[0-9一二三四五六七八九十]+[十百千][一二三四五六七八九]?[道题].*"),"请将题数写成 1 至 30 的数字");
        return 1;
    }

    static FindIntent parse(FindRequest request, String resolved) {
        var intent = new FindIntent();
        String original=Normalizer.normalize(request.text(),Normalizer.Form.NFKC).strip();
        var prefix=GRADE.matcher(original);
        if (prefix.find()) {
            intent.grade="G"+number(prefix.group(1));
            original=original.substring(prefix.end());
        }
        String input = normalize(original);
        intent.separate = input.matches(".*第[一1]问.*第[二2]问.*");
        intent.primary = input.contains("主讲") || input.contains("主解法");
        if (input.matches(".*第[一二三四五六七八九十0-9]+问.*") && !intent.separate && request.anchor().isEmpty()) {
            intent.unresolved="请确认要查的原题和小问。";
        }
        if (intent.separate && input.matches(".*第[三四五六七八九十3-9]问.*")) {
            intent.unresolved="请把三问及以上的要求拆开核对。";
        }
        for (String clause : input.split("[,。；;！!？?、]|(?=第[一二12]问|也不要|也别|最好|优先|尽量|不能|不要|别给|别用|排除|不用|不得|不许|不画|不列|禁止)")) {
            if (intent.separate && clause.matches("第[一二12]问.*")) {
                intent.position=clause.matches("第[一1]问.*")?1:2;
            }
            intent.clause(clause);
        }
        boolean recognizedSubject=intent.rules.keySet().stream()
                .anyMatch(k->!k.startsWith("LEVEL_") && !k.startsWith("TYPE_") && !"FILL".equals(k));
        intent.position=0;
        if (intent.grade!=null) { intent.put("GRADE",prefix.group().strip(),"must","原话"); }
        if (!request.points().isEmpty()) {
            intent.put("POINTS","同问考点 "+request.points(),"must","已选条件");
        }
        if (!request.levels().isEmpty()) {
            intent.put("LEVELS","指定难度 "+request.levels(),"must","已选条件");
        }
        if (request.method()!=null) {
            intent.put("METHOD_CODE","指定方法 "+request.method(),"must","已选条件");
        }
        if (resolved!=null && NEG.matcher(input).find()) {
            intent.unresolved="原话含否定和别名，请分别指定要排除的讲法与保留的目标。";
        }
        if (resolved!=null) {
            intent.put(resolved.startsWith("KP:")?"POINT_ALIAS":"METHOD_ALIAS","已核别名 "+resolved,"must","本次澄清");
        }
        boolean grouped=intent.grade!=null && original.matches(".*\\s+.*");
        boolean codeOnly = request.method() != null && original.equals(request.method());
        if (!codeOnly && !recognizedSubject && (resolved==null || grouped)) {
            String phrase = input.replaceAll("(?:必须是|只要|优先|最好是|最好)?(?:填空|选择|解答|计算|应用|探究)题?", "")
                    .replaceAll("(?:只要|最好|优先)?第?[一二两三四五1-5]档","").replaceAll("^[,。]+|[,。]+$","").replaceFirst("^(?:请|帮我|再)*(?:找(?!规律)|查|搜)(?:一下|[一二两三四五六七八九十0-9]+道)?","")
                    .replaceFirst("的?题[。?]?$","").replaceFirst("的$","");
            if (grouped && !NEG.matcher(phrase).find()
                    && phrase.equals(input) && phrase.length()<=48) {
                intent.terms(original);
            } else if (phrase.length()>=2 && phrase.length()<=48 && !NEG.matcher(phrase).find()) {
                intent.put("LITERAL",phrase,"must","原话");
                intent.keywords.add(phrase);
            } else if (intent.rules.isEmpty() || !phrase.isBlank()) {
                intent.unresolved="请写明要找的考点、所求或具体讲法。";
            }
        }
        request.overrides().forEach((key,mode)->{
            Condition old = intent.rules.get(key);
            verify(old!=null,"条件已经变化，请重新查题");
            verify(!"GRADE".equals(key) || "must".equals(mode),"请直接在原话中修改年级范围");
            intent.rules.put(key,new Condition(key,old.label(),mode,"本次澄清"));
        });
        if (intent.separate && intent.rules.values().stream().anyMatch(c->reasoning(c)
                && !"off".equals(c.mode()) && !intent.applies.get(c.key()).contains(0))) {
            intent.unresolved="两问的讲法要求请按问分开核对。";
        }
        if (intent.rules.values().stream().allMatch(c->c.mode().equals("off"))) {
            intent.unresolved="请至少保留一个查题条件。";
        }
        return intent;
    }

    // Keep the teacher's word boundaries. A retrieval keyword is never sufficient proof of all terms.
    private void terms(String text) {
        var words=new java.util.LinkedHashSet<String>();
        for (String token:text.split("\\s+")) {
            String term=normalize(token);
            if (term.equals("时针分针") || term.equals("分针时针")) {
                words.add("时针");
                words.add("分针");
            } else if (term.equals("认识整时")) { words.add("整时"); }
            else if (term.contains("中的") && !term.endsWith("中的")) {
                for (String part:term.split("中的")) { words.add(part); }
            } else { words.add(term); }
        }
        if (words.size()>8 || words.stream().anyMatch(w->w.length()<2)) {
            unresolved="请用空格分开 2 至 8 个要同时满足的词组。";
            return;
        }
        int i=0;
        for (String word:words) { add("TERM_"+(++i),word,"must",word); }
    }

    String grade() { return grade; }
    String literal() {
        var item=rules.get("LITERAL");
        return item!=null && "must".equals(item.mode()) ? item.label():null;
    }

    private String initial(String s) {
        return NEG.matcher(s).find() ? "exclude" : s.matches(".*(最好|尽量|优先|尽可能).*") ? "prefer":"must";
    }
    private void clause(String s) {
        if (s.isEmpty()) { return; }
        String mode = initial(s);
        int prior = rules.size();
        boolean negative = "exclude".equals(mode);
        if (s.matches(".*(带图|有图|无图|含图|必须.*(年级|册|章|学期|教材)|只能用|只用.*法|超纲).*")) {
            unresolved="题图、教学范围或指定条件需要确认，请明确后再查。";
        }
        if (s.contains("圆规") && !s.contains("圆规转移法") && !(negative && s.contains("开口"))) {
            boolean banned=s.matches(".*(别用|不用|不能用|不要用|排除|不使用)圆规.*");
            add("COMPASS","使用圆规",negative && !banned?"must":mode,"圆规");
        }
        if (negative && s.matches(".*(直尺|公共比较线|方程).*(排序|比长短).*")) {
            mode="must";
        }
        if (s.matches(".*(比长短|比较长短|比较长度|长度比较|比长度|比较线段|哪条更长|长短比较).*")) {
            add("LENGTH","比较长短",mode,"更长");
        }
        if (s.matches(".*([从由]短到长|排序|[从由]长到短|按长短).*")) {
            if (!"exclude".equals(mode) && !rules.containsKey("LENGTH") && s.matches(".*(线段|圆规|从短到长|从长到短).*")) {
                add("LENGTH","比较长短",mode,"更长");
            }
            if (s.matches(".*[从由]短到长.*")) { add("ASC","从短到长",mode,null); }
            if (s.matches(".*[从由]长到短.*")) { add("DESC","从长到短",mode,null); }
            if (s.matches(".*[三3]条.*")) { add("SORT_THREE","三条线段排序",mode,"从短到长"); }
            else { add("SORT","排序",mode,"排序"); }
        }
        if (s.matches(".*[四4]条线段.*")) { add("FOUR","四条线段",mode,"线段"); }
        if (s.contains("开口") || s.contains("保持什么不变")) {
            if (s.contains("变大") || s.contains("改变")) { add("CHANGED","开口变大",mode,"开口"); }
            else if (s.contains("保持") || s.contains("不变")) { add("FIXED","保持开口不变",mode,"保持"); }
            else { add("OPEN","只问开口",mode,"开口"); }
        }
        if (s.contains("方向") || s.contains("横放")) { add("DIRECTION","方向变化与长度",mode,"横放"); }
        if (s.matches(".*(生活购物|买东西|购物|商店).*")) { add("SHOP","购物情境",mode,"买"); }
        if (s.contains("平均数")) { add("MEAN","求平均数",mode,"平均"); }
        if (s.matches(".*(移多补少|一样多|同样多|匀给|匀一匀).*")) { add("EQUALIZE","移多补少",mode,"一样多"); }
        if (s.matches(".*(读温度|温度计读数|直接读数|直接读.*温度).*")) { add("THERMOMETER","直接读温度",mode,"温度计"); }
        TYPES.forEach((name,code)->{
            if (s.contains(name)) { add("TYPE_"+code,name,initial(s),null); }
        });
        if (s.contains("填空")) { add("FILL","填空题",mode,"填空"); }
        if (s.matches(".*[二两2]种.*") && s.matches(".*(解法|思路|方法).*")) { add("TWO_SOLUTIONS","两种独立讲法",mode,null); }
        if (s.contains("逐对比较")) { add("PAIR","逐对比较",mode,null); }
        if (s.contains("公共比较线")) { add("COMMON_LINE","画公共比较线",negative?"exclude":mode,null); }
        if (s.contains("直尺")) { add("RULER","直尺",negative?"exclude":mode,null); }
        if (s.contains("方程")) { add("EQUATION","列方程",negative?"exclude":mode,null); }
        if (s.contains("圆规转移法")) { add("TRANSFER","圆规转移法",mode,"圆规"); }
        if (s.contains("验算") && s.contains("主解")) { add("CHECK","验算作主法",mode,null); }
        var level = LEVEL.matcher(s);
        if (level.find()) {
            int n = number(level.group(1));
            verify(n>=1 && n<=5,"请指定 1 至 5 档难度");
            add("LEVEL_"+n,n+" 档难度",mode,null);
        }
        if (prior==rules.size() && s.matches(".*(必须|不得|不许|不要|别给|只限|不能|不用|仅限|只要).*")) {
            unresolved="有一项要求尚未识别，请明确条件后再查。";
        }
    }

    private void add(String key,String label,String mode,String token) {
        put(key,label,mode,"原话");
        if (token!=null && !"exclude".equals(mode) && !keywords.contains(token)) { keywords.add(token); }
    }
    private void put(String key,String label,String mode,String source) {
        applies.computeIfAbsent(key,unused->new java.util.HashSet<>()).add(position);
        var old = rules.get(key);
        if (old!=null && !old.mode().equals(mode) && !old.mode().equals("prefer") && !"prefer".equals(mode)) {
            unresolved="同一条件同时要求和排除，请核对「"+label+"」。";
        } else if (old==null || "prefer".equals(old.mode())) {
            rules.put(key,new Condition(key,label,mode,source));
        }
    }
    static boolean reasoning(Condition c) { return REASONING.contains(c.key()); }
    boolean needsEvidence() {
        return rules.values().stream().anyMatch(c->!"off".equals(c.mode())
                && (reasoning(c) || c.key().startsWith("POINT")));
    }
    boolean primary() { return primary; }
    boolean separate() { return separate; }
    boolean applies(String key,int ordinal) {
        var scopes=applies.get(key);
        return !separate || scopes.contains(0) || scopes.contains(ordinal);
    }
    List<Condition> conditions() { return List.copyOf(rules.values()); }
    List<String> keywords() { return List.copyOf(keywords); }
    String unresolved() { return unresolved; }
}
