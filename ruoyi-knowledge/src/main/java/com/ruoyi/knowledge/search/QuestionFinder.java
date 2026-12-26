package com.ruoyi.knowledge.search;

import com.ruoyi.knowledge.domain.KbQuestion;
import com.ruoyi.knowledge.review.KbQualityRead;
import com.ruoyi.knowledge.search.PartMatch.Group;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static com.ruoyi.knowledge.search.FindRequest.verify;

@Service
public class QuestionFinder {
    public record Row(String questionId,String rowVersion,String contentRevisionId,String partKey,
                      String title,String reason,List<String> channels,String status,boolean usable,
                      String readinessContentHash,List<String> requiresPartKeys,List<FindEvidence.Solution> solutions) {}
    public record Reply(int requested,int count,int gap,List<String> gaps,boolean candidateSearchLimited,
                        List<FindIntent.Condition> conditions,String clarification,List<FindAliases.Choice> choices,
                        List<Row> results,List<Row> pending,List<Row> near) {}
    private record Match(Row row,int rank) {}
    private final FindAliases aliases;
    private final FindQuestionBody body;
    private final FindPool pool;
    private final FindEvidence evidence;

    public QuestionFinder(FindAliases aliases,FindQuestionBody body,FindPool pool,FindEvidence evidence) {
        this.aliases=aliases;
        this.body=body;
        this.pool=pool;
        this.evidence=evidence;
    }

    public boolean matchesOwnDraft(Map<String,Object> pin,String author) {
        return body.matchesOwnDraft(pin,author);
    }

    @KbQualityRead
    @Transactional(readOnly=true)
    public Object detail(Map<String,Object> data) { return body.detail(data); }

    public Reply find(Map<String,Object> input) {
        long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(3);
        var request=FindRequest.parse(input);
        var anchor=request.anchor().isEmpty()?null:body.pinned(request.anchor(),false);
        int ordinal=FindIntent.requestedPart(request.text());
        if (ordinal>0 && (anchor==null || body.parts(anchor).stream().noneMatch(p->p.ordinal()==ordinal
                && p.part().equals(request.anchor().get("partKey"))))) {
            return ask(request.limit(),"原话中的问序与参考题范围不一致，请确认具体小问。",List.of());
        }
        String subject=request.subject();
        if (anchor!=null) {
            verify(subject==null || subject.equals(anchor.getSubject()),"参考题的学科和指定范围不一致");
            subject=anchor.getSubject();
        }
        int limit=request.limit();
        var options=aliases.choices(subject,request.text(),request.scope());
        String alias=request.target();
        if (alias!=null) {
            verify(options.stream().anyMatch(option->option.key().equals(request.target())),"别名范围或状态已变化，请重新查找");
        } else if (options.size()>1) {
            return ask(limit,"这个说法有多个已核含义，请先选定本次所指。",options);
        } else if (!options.isEmpty()) { alias=options.get(0).key(); }
        var plan=FindIntent.parse(request,alias);
        if (plan.unresolved()!=null) { return ask(limit,plan.unresolved(),List.of()); }
        if (anchor==null && request.text().matches(".*(上次|昨天|照这道|像这题).*")) {
            return ask(limit,"请先从原任务确认参考题和版本。",List.of());
        }
        var candidates=pool.gather(request,plan,anchor,subject,alias,deadline);
        return verifyCandidates(request,plan,candidates,subject,alias,deadline);
    }

    private Reply verifyCandidates(FindRequest request,FindIntent plan,FindPool.Pool candidates,
                                   String subject,String alias,long deadline) {
        int limit=request.limit();
        var gaps=new LinkedHashSet<>(candidates.gaps());
        var judge=new PartMatch(request,plan,alias);
        var scope=request.methodScope(plan);
        List<Match> exact=new ArrayList<>();
        List<Row> pending=new ArrayList<>(),near=new ArrayList<>();
        boolean limited=candidates.limited();
        List<Long> ids=candidates.rows().stream().map(FindPool.Entry::question)
                .filter(q->"READY".equals(q.getStatus())).map(KbQuestion::getId).distinct().toList();
        if (!ids.isEmpty()) {
            if (System.nanoTime()>=deadline) {
                gaps.add(TIME_LIMIT);
            } else {
                try {
                    body.inspectMany(ids,rows->verifyWindow(candidates,rows,ids.size(),subject,plan,scope,judge,limit,
                            deadline,exact,pending,near,gaps));
                } catch (QueryTimeoutException timeout) {
                    // A failed batch is not evidence. Do not retry the same expensive path per question.
                    exact.clear();
                    pending.clear();
                    near.clear();
                    gaps.add("批量资格或讲法核验超时，未计入可用数。");
                    limited=true;
                }
            }
        }
        limited|=gaps.contains(TIME_LIMIT);
        exact.sort(Comparator.comparingInt(Match::rank).reversed());
        var questions=new LinkedHashSet<String>();
        var rows=new ArrayList<Row>();
        for (var result:exact) {
            String id=result.row().questionId();
            if (questions.size()==limit && !questions.contains(id)) { continue; }
            questions.add(id);
            rows.add(result.row());
        }
        if (scope!=null && questions.size()<limit) {
            gaps.add("仅计入主辅解法均有已学依据的完整讲法，未定位或超出进度的讲法不计入。");
        }
        return new Reply(limit,questions.size(),limit-questions.size(),List.copyOf(gaps),limited,
                plan.conditions(),null,List.of(),rows,pending.stream().limit(12).toList(),near.stream().limit(12).toList());
    }

    private void verifyWindow(FindPool.Pool candidates,Map<Long,KbQuestion> rows,int expected,String subject,
                              FindIntent plan,MethodScope scope,PartMatch judge,int limit,long deadline,List<Match> exact,
                              List<Row> pending,List<Row> near,LinkedHashSet<String> gaps) {
        if (rows.size()!=expected) { gaps.add("部分题仅供浏览或资格已变化，缺少当前可选用依据。"); }
        if (System.nanoTime()>=deadline) { gaps.add(TIME_LIMIT); return; }
        var batch=scope!=null ? evidence.batch(List.copyOf(rows.values()),scope,subject)
                : plan.needsEvidence() ? evidence.batch(List.copyOf(rows.values())) : null;
        boolean prefers=plan.conditions().stream().anyMatch(c->"prefer".equals(c.mode()));
        int selected=0;
        for (var candidate:candidates.rows()) {
            if (System.nanoTime()>=deadline) { gaps.add(TIME_LIMIT); break; }
            var seed=candidate.question();
            var q=rows.get(seed.getId());
            if (q==null || !"READY".equals(seed.getStatus())
                    || !Objects.equals(seed.getRowVersion(),q.getRowVersion())
                    || !Objects.equals(seed.getContentRevisionId(),q.getContentRevisionId())
                    || subject!=null && !subject.equals(q.getSubject())) { continue; }
            int before=exact.size();
            try {
                classify(q,plan,judge,candidate,exact,pending,near,batch);
            } catch (QueryTimeoutException timeout) {
                gaps.add("部分题未完成当前资格或讲法核验，未计入可用数。");
                pending.add(unknown(seed,candidate,"资格或讲法待复查"));
            }
            if (exact.size()>before && ++selected>=limit && !prefers) { break; }
        }
    }

    private static final String TIME_LIMIT="核对已达到本次时间上限，请缩小范围后再查。";

    private static Reply ask(int count,String why,List<FindAliases.Choice> options) {
        return new Reply(count,0,count,List.of(),false,List.of(),why,options,List.of(),List.of(),List.of());
    }

    private static Row unknown(KbQuestion q,FindPool.Entry entry,String why) {
        var channels=new LinkedHashSet<>(entry.base());
        entry.indexed().forEach(h->channels.add(h.channel()));
        return new Row(q.getId().toString(),q.getRowVersion().toString(),Objects.toString(q.getContentRevisionId(),null),
                null,"题号 "+q.getId(),why,List.copyOf(channels),"READY",false,null,List.of(),List.of());
    }

    private void classify(KbQuestion q,FindIntent plan,PartMatch judge,FindPool.Entry candidate,
                          List<Match> exact,List<Row> pending,List<Row> near,FindEvidence.Batch batch) {
        var pieces=body.parts(q);
        if (pieces.isEmpty()) { pending.add(unknown(q,candidate,"请核对当前题版、小问键和原图")); return; }
        List<Match> question=new ArrayList<>();
        for (var piece:pieces) {
            if (plan.separate() && piece.ordinal()>2) { continue; }
            var channels=candidate.channels(piece.part());
            if (channels.isEmpty() && plan.literal()!=null && !piece.part().isEmpty()
                    && (FindIntent.normalize(piece.common()).contains(plan.literal())
                    || FindIntent.normalize(piece.prompt()).contains(plan.literal()))) {
                // A whole hit locates a quoted passage. Only the verified current projection can name this part.
                channels=candidate.channels("");
            }
            if (channels.isEmpty()) { continue; }
            var facts=plan.needsEvidence()
                    ? batch.read(q.getContentRevisionId(),piece.part(),q.getSubject(),q.getKpIds(),piece.requires())
                    : new FindEvidence.Facts(java.util.Set.of(),List.of(),false);
            var ruling=judge.check(new PartMatch.Input(piece.part(),piece.ordinal(),piece.common(),piece.prompt(),
                    q.getDifficultyLevel(),q.getQuestionType(),facts));
            if (ruling.group()==Group.DROP) { continue; }
            boolean usable=ruling.group()==Group.EXACT;
            String title=piece.prompt().isBlank()?"请核对原图":piece.prompt();
            var row=new Row(q.getId().toString(),q.getRowVersion().toString(),Objects.toString(q.getContentRevisionId(),null),
                    piece.part().isEmpty()?null:piece.part(),title.substring(0,Math.min(90,title.length())),ruling.why(),
                    channels,"READY",usable,usable?q.getContentHash():null,usable?piece.requires():List.of(),ruling.solutions());
            if (usable) { question.add(new Match(row,ruling.preference())); }
            else if (ruling.group()==Group.PENDING) { pending.add(row); }
            else { near.add(row); }
        }
        if (!plan.separate() || question.size()==2) { exact.addAll(question); }
        else if (!question.isEmpty()) { pending.add(unknown(q,candidate,"两问未同时满足要求")); }
    }
}
