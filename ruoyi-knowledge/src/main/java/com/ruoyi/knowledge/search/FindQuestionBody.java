package com.ruoyi.knowledge.search;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.domain.KbQuestion;
import com.ruoyi.knowledge.importing.KbCurrentPartProjection;
import com.ruoyi.knowledge.review.KbReviewService;
import com.ruoyi.knowledge.service.IKbQuestionService;
import org.jsoup.Jsoup;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import com.ruoyi.knowledge.review.KbQualityRead;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static com.ruoyi.knowledge.search.FindRequest.id;
import static com.ruoyi.knowledge.search.FindRequest.key;
import static com.ruoyi.knowledge.search.FindRequest.verify;
import static com.ruoyi.knowledge.search.FindRequest.version;

@Component
public class FindQuestionBody {
    record Piece(String part,int ordinal,String common,String prompt,List<String> requires) {}
    record Detail(String questionId,String rowVersion,String contentRevisionId,String contentHash,String partKey,
                  List<String> requiresPartKeys,String stemHtml,String partHtml,List<String> assetIds,
                  List<FindEvidence.Solution> solutions,boolean usable) {}
    private final IKbQuestionService questions;
    private final KbCurrentPartProjection projection;
    private final KbReviewService reviews;
    private final FindEvidence evidence;

    FindQuestionBody(IKbQuestionService questions,KbCurrentPartProjection projection,KbReviewService reviews,
                     FindEvidence evidence) {
        this.questions=questions;
        this.projection=projection;
        this.reviews=reviews;
        this.evidence=evidence;
    }

    List<Long> unavailableIds(List<Long> ids) { return reviews.unavailableIds(ids); }

    // Only for saving/reading pending work. This predicate never returns a selectable question.
    boolean matchesOwnDraft(Map<String,Object> pin,String author) {
        long qid=id(pin.get("questionId"));
        var q=questions.get(qid);
        if (author==null || author.isBlank() || q==null || !author.equals(q.getCreateBy())
                || !"DRAFT".equals(q.getStatus()) || !"EXERCISE".equals(q.getContentKind())
                || !Objects.equals(q.getId(),qid) || !Objects.equals(q.getRowVersion(),version(pin.get("rowVersion")))
                || !Objects.equals(q.getContentRevisionId(),id(pin.get("contentRevisionId")))
                || q.getContentHash()==null || !q.getContentHash().equals(pin.get("contentHash"))) { return false; }
        for (var piece:parts(q)) {
            if (!piece.part().equals(pin.get("partKey")) || !piece.requires().equals(pin.get("requiresPartKeys"))) { continue; }
            if (piece.part().isEmpty()) { return "SINGLE".equals(q.getUnitKind()); }
            return projection.read(q,piece.part()).missing()==null
                    && piece.requires().stream().allMatch(k->projection.read(q,k).missing()==null);
        }
        return false;
    }

    KbQuestion current(long id) {
        var row=questions.get(id);
        if (row==null || !Long.valueOf(id).equals(row.getId()) || row.getRowVersion()==null
                || !"READY".equals(row.getStatus()) || row.getContentHash()==null
                || !row.getContentHash().matches("[a-f0-9]{64}")) { return null; }
        var status=reviews.readiness(id);
        if (status==null || !status.eligible() || !"READY".equals(status.status())
                || !status.questionId().equals(Long.toString(id)) || !status.rowVersion().equals(row.getRowVersion().toString())
                || !row.getContentHash().equals(status.contentHash())) { return null; }
        return row;
    }

    static final class MissingApproval extends RuntimeException {}
    @KbQualityRead
    @Transactional(readOnly=true)
    public void inspect(long id,java.util.function.Consumer<KbQuestion> check) {
        var row=current(id);
        if (row!=null) { check.accept(row); }
        else { throw new MissingApproval(); }
    }

    @KbQualityRead
    @Transactional(readOnly=true)
    public KbQuestion pinned(Map<String,Object> pin,boolean detail) {
        long questionId=id(pin.get("questionId"));
        var filter=new com.ruoyi.knowledge.dto.KbQuestionQuery();
        filter.setPurpose("NORMAL");
        filter.setStatus("READY");
        filter.setIds(List.of(questionId));
        questions.prepareQuery(filter);
        var visible=questions.list(filter);
        if (visible.size()!=1 || !Long.valueOf(questionId).equals(visible.get(0).getId())) { throw stale(); }
        var row=current(questionId);
        if (row==null || !Objects.equals(row.getRowVersion(),visible.get(0).getRowVersion())
                || !Objects.equals(row.getContentRevisionId(),visible.get(0).getContentRevisionId())
                || row.getRowVersion()!=version(pin.get("rowVersion"))
                || pin.get("contentRevisionId")!=null && !Objects.equals(row.getContentRevisionId(),id(pin.get("contentRevisionId")))
                || pin.get("contentRevisionId")==null && row.getContentRevisionId()!=null && (detail || pin.containsKey("contentRevisionId"))
                || detail && !row.getContentHash().equals(pin.get("contentHash"))) { throw stale(); }
        if (pin.get("partKey")!=null && !"".equals(pin.get("partKey"))) {
            var key=key(pin.get("partKey"));
            if (row.getContentRevisionId()==null || projection.read(row,key).missing()!=null) { throw stale(); }
        }
        return row;
    }

    List<Piece> parts(KbQuestion q) {
        var whole=projection.read(q,null);
        if (whole.missing()!=null) { return List.of(); }
        var keys=whole.partKeys();
        var parsed=Jsoup.parseBodyFragment(whole.stemHtml()).body();
        if (keys.isEmpty()) {
            if (!parsed.select("[data-kb-role=group],[data-item-key]").isEmpty()
                    || parsed.text().matches("(?s).*[（(]1[)）].*[（(]2[)）].*")) { return List.of(); }
            return List.of(new Piece("",1,"",parsed.text(),List.of()));
        }
        var group=parsed.selectFirst("[data-kb-role=group]");
        if (group==null || group.childrenSize()!=keys.size() || keys.size()>64) { return List.of(); }
        group.remove();
        List<Piece> parts=new ArrayList<>();
        for (int n=0;n<keys.size();n++) {
            var selected=group.child(n);
            if (!keys.get(n).equals(selected.attr("data-item-key"))) { return List.of(); }
            List<String> required=List.of();
            // Conservatively keep drawing prerequisites. They never count as additional matches.
            if (n>0 && (selected.text().matches(".*(上[一1]?问|前[一1]?问|据此|根据.*结果|哪条更长).*")
                    || !group.child(n-1).select("img").isEmpty() && parsed.select("img").isEmpty())) {
                required=List.copyOf(keys.subList(0,n));
            }
            parts.add(new Piece(keys.get(n),n+1,parsed.text(),selected.text(),required));
        }
        return parts;
    }

    Detail detail(Map<String,Object> query) {
        verify(query!=null && Set.of("questionId","rowVersion","contentRevisionId","partKey","requiresPartKeys",
                "contentHash").containsAll(query.keySet()),"详情字段无效");
        var q=pinned(query,true);
        String part=query.get("partKey")==null || "".equals(query.get("partKey")) ? "" : key(query.get("partKey"));
        var piece=part.isEmpty()?new Piece("",1,"","",List.of())
                :parts(q).stream().filter(p->p.part().equals(part)).findFirst().orElseThrow(FindQuestionBody::stale);
        if (!piece.requires().equals(query.getOrDefault("requiresPartKeys",List.of()))) { throw stale(); }
        var selected=projection.read(q,part.isEmpty()?null:part);
        if (selected.missing()!=null) { throw stale(); }
        var visible=new LinkedHashSet<>(selected.assetIds());
        var stem=new StringBuilder(selected.stemHtml());
        for (String prerequisite:piece.requires()) {
            var dependency=projection.read(q,prerequisite);
            if (dependency.missing()!=null) { throw stale(); }
            stem.append("<div>").append(dependency.partHtml()).append("</div>");
            visible.addAll(dependency.assetIds());
        }
        var paths=evidence.read(q.getContentRevisionId(),part,q.getSubject(),q.getKpIds(),piece.requires()).paths();
        return new Detail(q.getId().toString(),q.getRowVersion().toString(),Objects.toString(q.getContentRevisionId(),null),
                q.getContentHash(),part.isEmpty()?null:part,piece.requires(),stem.toString(),selected.partHtml(),
                List.copyOf(visible),paths.stream().map(FindEvidence.Path::summary).toList(),true);
    }

    private static ServiceException stale() {
        return new ServiceException("题版、小问、前置材料或资格已变化，请保留条件重新核对",409);
    }
}
