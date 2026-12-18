package com.ruoyi.knowledge.composition;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.SecurityUtils;
import com.ruoyi.knowledge.catalog.KbCatalogProfile;
import com.ruoyi.knowledge.catalog.KbExamDetail;
import com.ruoyi.knowledge.catalog.KbRegionLink;
import com.ruoyi.knowledge.domain.KbOccurrence;
import com.ruoyi.knowledge.domain.KbSource;
import com.ruoyi.knowledge.mapper.*;
import com.ruoyi.knowledge.review.KbQualityWrite;
import com.ruoyi.knowledge.review.KbReviewGate;
import com.ruoyi.knowledge.service.IKbCatalogService;
import com.ruoyi.knowledge.service.IKbSourceService;
import com.ruoyi.knowledge.storage.IKbAssetService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.math.BigDecimal;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** An exam occurrence may be added only inside the audited candidate transaction.
 * The catalogue-only action below completes descriptive tables, never source content or verification. */
@Service
public class KbPaperOccurrenceCompletion {
    private final KbCompositionMapper papers;
    private final KbMaterialMapper materials;
    private final KbSourceMapper sourceRows;
    private final IKbSourceService sources;
    private final KbOccurrenceMapper occurrences;
    private final IKbCatalogService catalog;
    private final IKbAssetService assets;
    private final KbReviewGate gate;

    public KbPaperOccurrenceCompletion(KbCompositionMapper papers, KbMaterialMapper materials,
            KbSourceMapper sourceRows, IKbSourceService sources, KbOccurrenceMapper occurrences,
            IKbCatalogService catalog, IKbAssetService assets, KbReviewGate gate) {
        this.papers = papers;
        this.materials = materials;
        this.sourceRows = sourceRows;
        this.sources = sources;
        this.occurrences = occurrences;
        this.catalog = catalog;
        this.assets = assets;
        this.gate = gate;
    }

    private static void require(boolean condition, String reason) {
        if (!condition) throw new ServiceException(reason, 409);
    }
    private static boolean empty(String v) {
        return v == null || v.isBlank() || "UNKNOWN".equals(v);
    }
    private static String hash(Object v) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(JSON.toJSONBytes(v)));
        } catch (NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }

    private record Paper(KbSource source, long assetId, List<CompositionRules.Slot> slots) {}
    private Paper paper(long id, int version, long sourceId, long sourceVersion, long assetId, String sha) {
        require(id > 0 && version > 0 && sourceId > 0 && assetId > 0 && sha != null
                && sha.matches("[0-9a-f]{64}"), "缺少原卷版本或原件摘要");
        require(materials.lockById(id) != null && Objects.equals(papers.currentVersion(id), version),
                "原卷已换版");
        var references = materials.selectReferences(id);
        require(references.size() == 1 && Objects.equals(references.get(0).getSourceId(),sourceId),
                "原卷未唯一关联指定来源");
        require(sourceRows.lockById(sourceId) != null, "来源已不存在");
        KbSource s = sources.get(sourceId);
        require(Objects.equals(s.getRowVersion(),sourceVersion) && "EXAM".equals(s.getSourceKind())
                && s.getExamDetail() != null && s.getProfile() != null && !"RETIRED".equals(s.getProfile().getCatalogStatus())
                && !"REJECTED".equals(s.getAuthenticityStatus()) && !"REJECTED".equals(s.getExamDetail().getAuthenticityStatus())
                && !"ORIGINAL_ONLY".equals(s.getExtractionStatus()), "来源版本或可用性变更");
        require(s.getAttachments().stream().anyMatch(a -> Objects.equals(a.getAssetId(),assetId)
                && Objects.equals(a.getSourceId(),sourceId) && "ORIGINAL".equals(a.getRole()))
                && sha.equals(assets.requireOriginal(assetId).getSha256()), "原件与本卷不一致");
        var body = JSON.parseObject(papers.version(id,version));
        require(body != null && "EXAM".equals(body.getString("type")), "仅支持结构试卷");
        return new Paper(s,assetId,CompositionRules.orderedSlots(CompositionRules.validate(body,false)));
    }

    public record Supplement(Long sourceId, Long sourceVersion, Long assetId, String sha256,
            String examPurpose, String paperNature, String organizerLevel, String schoolName,
            List<KbRegionLink> regions, String basis, String planHash) {}
    public record Result(String status, Long sourceId, String planHash) {}

    // This action is a one-time DRAFT -> READY compare-and-set for the separate catalog tables.
    // Bumping the original source's row version would invalidate every signed question and descendant.
    @KbQualityWrite
    @Transactional
    public Result supplement(long id, int version, Supplement cmd, String actor) {
        require(cmd.sourceId()!=null && cmd.sourceVersion()!=null && cmd.assetId()!=null
                && !empty(cmd.basis()) && cmd.basis().length()<=1000, "缺少原件或核对说明");
        KbSource s=paper(id, version, cmd.sourceId(), cmd.sourceVersion(), cmd.assetId(), cmd.sha256()).source();
        var prior=s.getExamDetail();
        require("EXAM_PAPER".equals(s.getProfile().getResourceType()) && "DRAFT".equals(s.getProfile().getCatalogStatus())
                && "UNVERIFIED".equals(s.getAuthenticityStatus()) && "UNVERIFIED".equals(prior.getAuthenticityStatus())
                && prior.getIdentityFingerprint()==null && !empty(s.getSubject())
                && !empty(prior.getGrade()) && prior.getAcademicYearStart()!=null && prior.getExamYear()!=null
                && !empty(prior.getTerm()), "仅支持原件齐备、尚未核真且基础学段明确的草稿目录");
        var next=new KbSource();
        next.setId(s.getId()); next.setTitle(s.getTitle()); next.setAttachments(s.getAttachments());
        next.setAssetIds(s.getAssetIds()); next.setExtractionStatus(s.getExtractionStatus());
        var profile=new KbCatalogProfile();
        profile.setCatalogStatus("READY");
        if (empty(s.getProfile().getDescription())) profile.setDescription(cmd.basis());
        if (empty(s.getProfile().getOriginKind())) profile.setOriginKind("COLLECTED");
        if (empty(s.getProfile().getProvenanceStatus()) || "DECLARED".equals(s.getProfile().getProvenanceStatus()))
            profile.setProvenanceStatus("TRACEABLE");
        next.setProfile(profile);
        var detail=new KbExamDetail();
        detail.setExamPurpose(fill(prior.getExamPurpose(),cmd.examPurpose()));
        detail.setPaperNature(fill(prior.getPaperNature(),cmd.paperNature()));
        detail.setOrganizerLevel(fill(prior.getOrganizerLevel(),cmd.organizerLevel()));
        detail.setSchoolName(fill(prior.getSchoolName(),cmd.schoolName()));
        require(!empty(detail.getExamPurpose()) && !empty(detail.getPaperNature()),"缺少考试性质或类型");
        next.setExamDetail(detail);
        var regions=new ArrayList<>(s.getRegions());
        for (var r:Objects.requireNonNull(cmd.regions())) {
            require(Set.of("ORIGIN","EXAM_SCOPE","APPLICABLE").contains(r.getRole())
                    && r.getRegionCode()!=null, "缺少地区代码或角色");
            if (regions.stream().anyMatch(x->r.getRole().equals(x.getRole())
                    && r.getRegionCode().equals(x.getRegionCode()))) continue;
            require(!"APPLICABLE".equals(r.getRole()) &&
                    regions.stream().noneMatch(x->r.getRole().equals(x.getRole())), "禁止替换已有地区");
            var copy=new KbRegionLink(); copy.setRole(r.getRole()); copy.setRegionCode(r.getRegionCode());
            regions.add(copy);
        }
        next.setRegions(regions);
        catalog.prepareSource(next,s);
        require(Objects.equals(next.getSubject(),s.getSubject()) && "UNVERIFIED".equals(next.getAuthenticityStatus())
                && "EXAM".equals(next.getSourceKind()), "补目录不得改学科、来源类型或核真状态");
        String intent=hash(Arrays.asList(id,version,s.getId(),s.getRowVersion(),cmd.assetId(),cmd.sha256(),
                cmd.examPurpose(),cmd.paperNature(),cmd.organizerLevel(),cmd.schoolName(),cmd.basis(),
                regions.stream().map(r->r.getRole()+"/"+r.getRegionCode()).sorted().toList()));
        if (cmd.planHash()==null) return new Result("PLANNED",s.getId(),intent);
        require(intent.equals(cmd.planHash()),"目录预检已失效");
        sourceRows.saveExam(next);
        catalog.persist("SOURCE",s.getId(),next,actor,false);
        var after=sources.get(s.getId());
        require("READY".equals(after.getProfile().getCatalogStatus()) && Objects.equals(s.getRowVersion(),after.getRowVersion())
                && Objects.equals(s.getAuthenticityStatus(),after.getAuthenticityStatus())
                && Objects.equals(s.getAssetIds(),after.getAssetIds()),"补目录后原件或核实状态改变");
        return new Result("COMPLETED",s.getId(),intent);
    }

    static String fill(String old, String value) {
        require(empty(value) || empty(old) || old.equals(value), "不能覆盖已有目录信息");
        return empty(old) && !empty(value) ? value : old;
    }

    @Transactional(propagation=Propagation.MANDATORY)
    public String apply(long questionId, JSONArray origins, String actor) {
        require(gate.held() && SecurityUtils.hasPermi("knowledge:source:edit")
                && SecurityUtils.hasPermi("knowledge:material:query") && SecurityUtils.hasPermi("knowledge:source:query"),
                "需要题源维护权限和同版审核事务");
        require(origins!=null && !origins.isEmpty() && origins.size()<=100, "无有效来源");
        var seen=new HashSet<Long>();
        var facts=new ArrayList<Object>();
        for (int i=0;i<origins.size();i++) {
            JSONObject req=origins.getJSONObject(i);
            long id=req.getLongValue("compositionId"), sid=req.getLongValue("sourceId");
            int version=req.getIntValue("structureVersion"), number=req.getIntValue("number");
            require(seen.add(sid) && req.getLong("sourceVersion")!=null,"同卷重复或缺版本");
            var bound=paper(id,version,sid,req.getLong("sourceVersion"),req.getLongValue("assetId"),req.getString("sha256"));
            var slots=bound.slots();
            require(number>=1 && number<=slots.size() && slots.stream().filter(x->x.questionId()==questionId).count()==1,
                    "原题号超出范围或本卷重复题");
            var slot=slots.get(number-1);
            require(slot.questionId()==questionId && slot.key().equals(req.getString("slotId"))
                    && equalScore(slot.score(),req.getBigDecimal("score")), "原题位、顺序或分值改变");
            var existing=occurrences.forQuestions(List.of(questionId)).stream()
                    .filter(o->Objects.equals(o.getSourceId(),sid)).toList();
            require(existing.size()<=1 && Objects.equals(existing.isEmpty()?null:existing.get(0).getId(),
                    req.getLong("occurrenceId")), "同卷出处变更");
            var o=existing.isEmpty()?new KbOccurrence():occurrences.lockById(existing.get(0).getId());
            if (!existing.isEmpty()) require(o!=null && Objects.equals(o.getQuestionId(),questionId)
                    && Objects.equals(o.getSourceId(),sid) && Objects.equals(req.getLong("occurrenceVersion"),o.getRowVersion())
                    && ("UNVERIFIED".equals(o.getMatchStatus()) || "VERIFIED".equals(o.getMatchStatus()))
                    && (o.getEvidenceAssetId()==null || Objects.equals(o.getEvidenceAssetId(),bound.assetId())),
                    "只可补未核实、同卷且原证据一致的出处");
            if (!existing.isEmpty() && o.getEvidenceAssetId()!=null &&
                    (slot.score()==null || equalScore(slot.score(),o.getScore()))) {
                facts.add(Arrays.asList(id,version,number,slot.key(),sid,bound.assetId(),req.getString("sha256"),
                        o.getId(),o.getRowVersion(),o.getScore(),o.getMatchStatus(),o.getMatchedStemHash()));
                continue;
            }
            require(existing.isEmpty() || "UNVERIFIED".equals(o.getMatchStatus()), "已核实出处不允许改写");
            String note="结构卷 "+id+"@"+version+" 第"+number+"题位 "+slot.key();
            if (existing.isEmpty()) {
                o.setSourceId(sid); o.setQuestionId(questionId); o.setCreateBy(actor);
                o.setQuestionNo(String.valueOf(number)); o.setMatchStatus("UNVERIFIED");
            }
            if (slot.score()!=null && !equalScore(slot.score(),o.getScore())) {
                require(o.getV2PartScoresJson()==null || o.getV2PartScores().isEmpty(), "分项计分需另行核对");
                if (o.getScore()!=null) note+=" 原出处分值 "+o.getScore().toPlainString();
                o.setScore(slot.score());
            }
            var oldNote=o.getVerificationNote();
            o.setVerificationNote(empty(oldNote)?note:oldNote+"\n"+note);
            o.setEvidenceAssetId(bound.assetId()); o.setUpdateBy(actor);
            require((existing.isEmpty()?occurrences.insert(o):occurrences.update(o))==1,"出处版本冲突");
            facts.add(Arrays.asList(id,version,number,slot.key(),sid,bound.assetId(),req.getString("sha256"),o.getScore()));
        }
        return hash(facts);
    }
    static boolean equalScore(BigDecimal a, BigDecimal b) {
        return a==null ? b==null : b!=null && a.compareTo(b)==0;
    }
}
