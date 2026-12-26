package com.ruoyi.knowledge.search;

import com.github.pagehelper.PageHelper;
import com.ruoyi.knowledge.domain.KbQuestion;
import com.ruoyi.knowledge.dto.KbQuestionQuery;
import com.ruoyi.knowledge.search.index.SearchIndex;
import com.ruoyi.knowledge.service.IKbQuestionService;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Intersect recall with the public NORMAL view, including explicit textbook and exam restrictions. */
@Component
class FindPool {
    record Entry(KbQuestion question,Set<String> base,List<SearchIndex.Hit> indexed) {
        List<String> channels(String part) {
            var channels=new LinkedHashSet<>(base);
            for (var h:indexed) {
                if (part.equals(java.util.Objects.toString(h.partKey(),""))) {
                    channels.add(h.channel());
                }
            }
            return List.copyOf(channels);
        }
    }
    record Pool(List<Entry> rows,List<String> gaps,boolean limited) {}
    private static final int WINDOW=32;
    private final IKbQuestionService questions;
    private final SearchIndex index;
    private final FindEvidence evidence;
    private final FindAliases aliases;

    FindPool(IKbQuestionService questions,SearchIndex index,FindEvidence evidence,FindAliases aliases) {
        this.questions=questions;
        this.index=index;
        this.evidence=evidence;
        this.aliases=aliases;
    }

    private List<KbQuestion> normal(KbQuestionQuery query,Set<String> gaps) {
        try { return load(query); }
        catch (org.springframework.dao.QueryTimeoutException e) {
            gaps.add(query.getQuery()==null?"一组条件查询超时，其他结果仍需核验。":"题干查询超时，保留其他来源的合格题。");
            return List.of();
        }
    }

    private List<KbQuestion> load(KbQuestionQuery query) {
        query.setPageNum(1);
        // Explicit IDs have already been capped. SQL orders by id DESC, not by recall rank.
        int size=query.getIds()==null ? WINDOW+1 : Math.max(WINDOW+1,query.getIds().size());
        query.setPageSize(size);
        query.validatePage();
        questions.prepareQuery(query);
        PageHelper.startPage(1,size,false).setReasonable(false);
        try { return questions.list(query); }
        finally { PageHelper.clearPage(); }
    }

    private static KbQuestionQuery query(FindRequest request,FindIntent plan,String subject) {
        var q=request.query(subject);
        q.setGrade(plan.grade());
        return q;
    }

    Pool gather(FindRequest request,FindIntent plan,KbQuestion anchor,String subject,String target,long deadline) {
        Set<String> gaps=new LinkedHashSet<>();
        Map<Long,List<SearchIndex.Hit>> indexed=new LinkedHashMap<>();
        Set<Long> direct=new LinkedHashSet<>();
        Map<Long,Entry> candidates=new LinkedHashMap<>();
        boolean limited=false;
        boolean byCode = subject != null && request.method() != null && request.text().equals(request.method())
                && plan.conditions().stream().anyMatch(c -> "METHOD_CODE".equals(c.key()) && "must".equals(c.mode()));
        try {
            var recall = byCode ? new SearchIndex.Recall(List.of(), List.of(), false)
                    : index.recall(request.text(), WINDOW);
            limited=recall.limited();
            for (String msg:recall.gaps()) { gaps.add(describe(msg)); }
            for (var hit:recall.hits()) {
                if (hit.questionId()>0 && Set.of("FULLTEXT","VECTOR").contains(hit.channel())) {
                    indexed.computeIfAbsent(hit.questionId(),unused->new ArrayList<>()).add(hit);
                }
            }
        } catch (DataAccessException | java.util.concurrent.RejectedExecutionException unavailable) {
            gaps.add("检索副本暂不可用，继续按当前条件和题干查找。");
        }

        Set<Long> points=new LinkedHashSet<>(request.points());
        if (target!=null && target.startsWith("KP:")) { points.add(Long.valueOf(target.substring(3))); }
        if (subject!=null) {
            for (Long p:points) { direct.addAll(evidence.connected("KP",p.toString(),subject)); }
            if (request.method()!=null) { direct.addAll(evidence.connected("METHOD",request.method(),subject)); }
            if (target!=null && target.startsWith("METHOD:")) {
                direct.addAll(evidence.connected("METHOD",aliases.methodCode(target,subject),subject));
            }
        }
        var ids = new LinkedHashSet<>(direct);
        ids.addAll(indexed.keySet());
        if (!ids.isEmpty()) {
            var query=query(request,plan,subject);
            query.setIds(ids.stream().limit(96).toList());
            var allowed=normal(query,gaps);
            limited|=ids.size()>96 || direct.size()>=WINDOW;
            var byId=new LinkedHashMap<Long,KbQuestion>();
            for (var row:allowed) { byId.put(row.getId(),row); }
            for (Long id:ids) {
                var row=byId.get(id);
                if (row==null) { continue; }
                String version=row.getContentRevisionId()==null?"v:"+row.getRowVersion():"r:"+row.getContentRevisionId();
                var hits=indexed.getOrDefault(id,List.of()).stream().filter(h->version.equals(h.sourceVersion())).toList();
                if (hits.isEmpty() && !direct.contains(id)) { continue; }
                var entry=new Entry(row,new LinkedHashSet<>(),hits);
                if (direct.contains(id)) { entry.base().add("STRUCTURED"); }
                candidates.put(id,entry);
            }
        }
        if (points.isEmpty() && anchor!=null && anchor.getKpIds()!=null) { points.addAll(anchor.getKpIds()); }
        if (anchor!=null) { candidates.remove(anchor.getId()); }
        if (points.size()>4) { limited=true; }

        if (!byCode) {
            limited |= fallback(request, plan, subject, anchor, points, candidates, gaps, deadline);
        }
        // Only the visible stem participates. A sibling, a solution or a whole-question tag cannot prove a match.
        var ranked=new ArrayList<Ranked>();
        for (var candidate:candidates.values()) {
            int score=rank(candidate,plan,points);
            if (score>=0) { ranked.add(new Ranked(candidate,score)); }
        }
        ranked.sort(Comparator.comparingInt(Ranked::score).reversed());
        limited|=ranked.size()>WINDOW || gaps.stream().anyMatch(s->s.contains("查询超时"));
        if (limited) { gaps.add("本次只核对了部分候选，请缩小范围后续查。"); }
        return new Pool(ranked.stream().limit(WINDOW).map(Ranked::entry).toList(),List.copyOf(gaps),limited);
    }

    private boolean fallback(FindRequest request,FindIntent plan,String subject,KbQuestion anchor,Set<Long> points,
                             Map<Long,Entry> candidates,Set<String> gaps,long deadline) {
        boolean limited=false;
        String literal=plan.literal();
        // Reserve time for eligibility. Quoted fragments require a contiguous match, unlike n-gram FULLTEXT.
        long fallbackUntil=deadline-850_000_000L;
        boolean enough=literal!=null && candidates.values().stream().filter(e->contains(e.question(),literal))
                .limit(request.limit()).count()==request.limit();
        if (literal!=null && !enough && System.nanoTime()<fallbackUntil) {
            var query=query(request,plan,subject);
            query.setQuery(literal);
            query.setMatchMode("CONTAINS");
            limited|=collect(candidates,normal(query,gaps),"FULLTEXT");
        }
        // A strong literal match has no reason to scan unrelated pages of the same point.
        if (literal==null || candidates.values().stream().noneMatch(e->contains(e.question(),literal))) {
            for (Long point:points.stream().limit(4).toList()) {
                if (System.nanoTime()>=fallbackUntil) { limited=true; break; }
                var query=query(request,plan,subject);
                query.setKpId(point);
                query.setExpand(false);
                limited|=collect(candidates,normal(query,gaps),"STRUCTURED");
            }
            if (points.isEmpty() && (!request.filters().isEmpty() || anchor!=null)) {
                if (System.nanoTime()>=fallbackUntil) { limited=true; }
                else { limited|=collect(candidates,normal(query(request,plan,subject),gaps),"STRUCTURED"); }
            }
            var words=plan.grade()==null || plan.keywords().isEmpty()
                    ? plan.keywords():List.of(String.join(" ",plan.keywords()));
            for (String word:words.stream().limit(3).toList()) {
                if (System.nanoTime()>=fallbackUntil) { limited=true; break; }
                var query=query(request,plan,subject);
                query.setQuery(word);
                query.setMatchMode("FULLTEXT");
                limited|=collect(candidates,normal(query,gaps),"FULLTEXT");
            }
            limited|=words.size()>3;
        }
        if (anchor!=null) { candidates.remove(anchor.getId()); }
        if (System.nanoTime()>=fallbackUntil) {
            limited=true;
            gaps.add("召回已接近本次时间上限，先核对已找到的候选。");
        }
        return limited;
    }

    private record Ranked(Entry entry,int score) {}

    private static boolean contains(KbQuestion q,String literal) {
        return q.getStemText()!=null && FindIntent.normalize(q.getStemText()).contains(literal);
    }

    private static int rank(Entry entry,FindIntent plan,Set<Long> points) {
        var q=entry.question();
        if (!"READY".equals(q.getStatus())) { return -1; }
        if (q.getStemHtml()==null || q.getStemHtml().isBlank()) { return 0; }
        var body=org.jsoup.Jsoup.parseBodyFragment(q.getStemHtml()).body();
        body.select("[data-part=answer],[data-part=analysis],script,style").remove();
        var parts=body.select("[data-item-key]");
        parts.remove();
        String common=FindIntent.normalize(body.text());
        int best=coverage(common,"",plan);
        for (var part:parts) {
            best=Math.max(best,coverage(common,FindIntent.normalize(part.text()),plan));
        }
        if (best<0) { return -1; }
        int score=best*10;
        if (!points.isEmpty() && q.getKpIds()!=null && q.getKpIds().containsAll(points)) { score+=4; }
        if (!entry.indexed().isEmpty()) { score+=2; }
        if (entry.base().contains("FULLTEXT")) { score++; }
        return score;
    }

    private static int coverage(String common,String part,FindIntent plan) {
        String literal=plan.literal();
        if (literal!=null) {
            return part.contains(literal) ? 3 : common.contains(literal) ? 2 : -1;
        }
        int score=0;
        for (String word:plan.keywords()) {
            if (part.contains(word) || common.contains(word)) { score++; }
        }
        return score;
    }

    private static boolean collect(Map<Long,Entry> entries,List<KbQuestion> rows,String channel) {
        for (var q:rows) {
            entries.computeIfAbsent(q.getId(),unused->new Entry(q,new LinkedHashSet<>(),List.of())).base().add(channel);
        }
        return rows.size()>WINDOW;
    }
    private static String describe(String gap) {
        if (gap.equals("INDEX_NO_MATCH")) { return "本次索引未命中，已按条件及原题干复查。"; }
        if (gap.equals("VECTOR_TIMEOUT")) { return "向量检索超时，保留条件和全文结果。"; }
        if (gap.contains("FULLTEXT")) { return "全文检索未覆盖全部内容。"; }
        if (gap.contains("LIMIT")) { return "本次索引候选已截断。"; }
        return "向量索引尚未完全可用，按已有索引及条件查找。";
    }
}
