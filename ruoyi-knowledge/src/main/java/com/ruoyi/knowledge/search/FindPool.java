package com.ruoyi.knowledge.search;

import com.github.pagehelper.PageHelper;
import com.ruoyi.knowledge.domain.KbQuestion;
import com.ruoyi.knowledge.dto.KbQuestionQuery;
import com.ruoyi.knowledge.search.index.SearchIndex;
import com.ruoyi.knowledge.service.IKbQuestionService;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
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
        query.setPageSize(WINDOW+1);
        query.validatePage();
        questions.prepareQuery(query);
        PageHelper.startPage(1,WINDOW+1,false).setReasonable(false);
        try { return questions.list(query); }
        finally { PageHelper.clearPage(); }
    }

    Pool gather(FindRequest request, FindIntent plan, KbQuestion anchor,String subject,String target) {
        Set<String> gaps=new LinkedHashSet<>();
        Map<Long,List<SearchIndex.Hit>> indexed=new LinkedHashMap<>();
        Set<Long> direct=new LinkedHashSet<>();
        Map<Long,Entry> candidates=new LinkedHashMap<>();
        boolean limited=false;
        try {
            var recall=index.recall(request.text(),WINDOW);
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
        var ids=new LinkedHashSet<>(indexed.keySet());
        ids.addAll(direct);
        if (!ids.isEmpty()) {
            var query=request.query(subject);
            query.setIds(ids.stream().limit(96).toList());
            var allowed=normal(query,gaps);
            limited|=ids.size()>96 || allowed.size()>WINDOW || direct.size()>=WINDOW;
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
        if (points.size()>4) { limited=true; }
        for (Long point:points.stream().limit(4).toList()) {
            var query=request.query(subject);
            query.setKpId(point);
            query.setExpand(false);
            limited|=collect(candidates,normal(query,gaps),"STRUCTURED");
        }
        if (points.isEmpty() && (!request.filters().isEmpty() || anchor!=null)) {
            limited|=collect(candidates,normal(request.query(subject),gaps),"STRUCTURED");
        }
        for (String word:plan.keywords().stream().limit(3).toList()) {
            var query=request.query(subject);
            query.setQuery(word);
            query.setMatchMode("FULLTEXT");
            limited|=collect(candidates,normal(query,gaps),"FULLTEXT");
        }
        if (anchor!=null) { candidates.remove(anchor.getId()); }
        limited|=candidates.size()>WINDOW || plan.keywords().size()>3 || gaps.stream().anyMatch(s->s.contains("查询超时"));
        if (limited) { gaps.add("本次只核对了部分候选，请缩小范围后续查。"); }
        return new Pool(candidates.values().stream().limit(WINDOW).toList(),List.copyOf(gaps),limited);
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
