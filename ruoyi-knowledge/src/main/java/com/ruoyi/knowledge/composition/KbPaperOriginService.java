package com.ruoyi.knowledge.composition;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.catalog.KbRegionLink;
import com.ruoyi.knowledge.domain.KbOccurrence;
import com.ruoyi.knowledge.domain.KbSource;
import com.ruoyi.knowledge.service.IKbCatalogService;
import com.ruoyi.knowledge.storage.IKbAssetService;
import com.ruoyi.knowledge.storage.domain.KbAsset;
import com.ruoyi.knowledge.mapper.KbCompositionMapper;
import com.ruoyi.knowledge.mapper.KbMaterialMapper;
import com.ruoyi.knowledge.mapper.KbOccurrenceMapper;
import com.ruoyi.knowledge.mapper.KbQuestionMapper;
import com.ruoyi.knowledge.service.IKbSourceService;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

/** Reads catalogue provenance for a bound current exam. It never adds an approval fact to a shared question. */
@Service
public class KbPaperOriginService {
    private final KbCompositionMapper papers;
    private final KbMaterialMapper materials;
    private final IKbSourceService sources;
    private final KbOccurrenceMapper occurrences;
    private final KbQuestionMapper questions;
    private final IKbCatalogService catalog;
    private final IKbAssetService assets;

    public KbPaperOriginService(KbCompositionMapper papers, KbMaterialMapper materials, IKbSourceService sources,
            KbOccurrenceMapper occurrences, KbQuestionMapper questions, IKbCatalogService catalog, IKbAssetService assets) {
        this.papers = papers;
        this.materials = materials;
        this.sources = sources;
        this.occurrences = occurrences;
        this.questions = questions;
        this.catalog = catalog;
        this.assets = assets;
    }

    public record Region(String role, String code, String name, String basis) {}
    public record Position(String slotId, int number, String questionId, String questionVersion, String stemHash,
                           BigDecimal score, String mode, String occurrenceId, String occurrenceNumber,
                           String occurrenceStatus, boolean verifiedExam) {}
    public record Archive(int structureVersion, String sha256) {}
    public record Origin(String compositionId, int structureVersion, String sourceId, String sourceVersion,
                         String sourceTitle, String subject, String grade, String term, Integer academicYearStart,
                         Integer examYear, String examType, String examTypeBasis, String paperNature,
                         String authenticityStatus, List<Region> regions, List<String> originalAssetIds,
                         List<Position> positions, Archive importArchive) {}

    public Origin read(long id, int version) {
        if (id <= 0 || version <= 0) throw new ServiceException("卷号和结构版本必须是正整数", 400);
        // The reference table is keyed by material, not version. Never project its current link onto an old revision.
        require(Objects.equals(papers.currentVersion(id), version), "原卷绑定只适用于当前结构版本");
        long sourceId = boundSourceId(id);
        var source = sources.get(sourceId);
        require(source != null && Objects.equals(source.getId(), sourceId) && source.getRowVersion() != null
                && "EXAM".equals(source.getSourceKind()) && !blank(source.getSubject()) && !blank(source.getTitle())
                && !"REJECTED".equals(source.getAuthenticityStatus()), "来源无效或核实未通过");
        var exam = source.getExamDetail();
        require(exam == null || !"REJECTED".equals(exam.getAuthenticityStatus()), "原卷核实被驳回");
        require(source.getAttachments() != null, "来源缺少原件");
        var originals = source.getAttachments().stream().filter(a -> "ORIGINAL".equals(a.getRole()))
                .filter(a -> Objects.equals(a.getSourceId(), sourceId) && a.getAssetId() != null)
                .map(a -> a.getAssetId().toString()).distinct().toList();
        require(!originals.isEmpty(), "来源缺少原件");
        originals.forEach(assetId -> requireReadableOriginal(Long.valueOf(assetId)));
        // A catalogue label alone is not a current verification. Check the source's own identity and evidence.
        boolean verifiedSource = catalog.realExam(source) && exam != null && exam.getEvidenceAssetId() != null
                && source.getAttachments().stream().anyMatch(a -> Objects.equals(a.getSourceId(), sourceId)
                        && Objects.equals(a.getAssetId(), exam.getEvidenceAssetId()));
        if (verifiedSource && !originals.contains(exam.getEvidenceAssetId().toString())) {
            readReadyAsset(exam.getEvidenceAssetId());
        }
        var body = JSON.parseObject(papers.version(id, version));
        var slots = slots(body);
        require(!slots.isEmpty(), "试卷没有题位");
        var ids = slots.stream().map(CompositionRules.Slot::questionId).distinct().toList();
        require(ids.size() == slots.size(), "同一卷重复使用同一题，无法唯一映射出处");
        var questionIndex = questions.selectTeacherPageBodies(ids).stream()
                .collect(Collectors.toMap(q -> q.getId(), q -> q));
        var sameSource = occurrences.forQuestions(ids).stream()
                .filter(o -> Objects.equals(o.getSourceId(), sourceId))
                .collect(Collectors.groupingBy(KbOccurrence::getQuestionId));
        var positions = new ArrayList<Position>();
        for (var slot : slots) {
            var q = questionIndex.get(slot.questionId());
            require(q != null && q.getRowVersion() != null && ("DRAFT".equals(q.getStatus()) ||
                    "READY".equals(q.getStatus())) && Objects.equals(q.getSubject(), source.getSubject()),
                    "题目缺失、已停用或学科与卷源不符");
            var matches = sameSource.getOrDefault(slot.questionId(), List.of());
            require(matches.size() <= 1, "同卷同题存在多个出处，需核对原题号");
            var ref = matches.isEmpty() ? null : matches.get(0);
            require(ref == null || (ref.getId() != null && ("UNVERIFIED".equals(ref.getMatchStatus())
                    || "VERIFIED".equals(ref.getMatchStatus()))), "同卷出处状态无效或已被驳回");
            require(ref == null || slot.score() == null || ref.getScore() == null
                    || slot.score().compareTo(ref.getScore()) == 0, "题位分值与同卷出处冲突");
            String status = ref == null ? null : ref.getMatchStatus();
            if ("VERIFIED".equals(status) && (blank(q.getStemHash())
                    || !Objects.equals(q.getStemHash(), ref.getMatchedStemHash()))) status = "STALE";
            // Matching a stem and confirming the exam are separate facts. Never consult q.isRealExam:
            // that aggregate can be true because of an entirely different paper.
            boolean verifiedExam = verifiedSource && "VERIFIED".equals(status)
                    && "EXERCISE".equals(q.getContentKind()) && (!blank(ref.getQuestionNo())
                    || ref.getPageFrom() != null && ref.getPageFrom() > 0);
            positions.add(new Position(slot.key(), positions.size() + 1, q.getId().toString(),
                    q.getRowVersion().toString(), q.getStemHash(), slot.score(),
                    ref == null ? "VERSION_SLOT" : "SAME_SOURCE", ref == null ? null : ref.getId().toString(),
                    ref == null ? null : ref.getQuestionNo(), status, verifiedExam));
        }
        String purpose = consistent(source.getExamType(), exam == null ? null : exam.getExamPurpose(), "考试类型");
        String grade = consistent(source.getGrade(), exam == null ? null : exam.getGrade(), "年级");
        Integer year = consistent(source.getExamYear(), exam == null ? null : exam.getExamYear(), "年份");
        String basis = "CATALOG";
        if (blank(purpose)) {
            // Same order as KbCompositionCatalogMapper. A title inference never implies a verified exam.
            String title = source.getTitle();
            purpose = title.contains("期末") ? "FINAL" : title.contains("期中") ? "MIDTERM"
                    : title.contains("模拟") ? "MOCK" : null;
            basis = purpose == null ? "UNKNOWN" : "TITLE";
        }
        var regions = regions(source);
        var importArchive = archive(id, version, body, slots);
        // This read spans multiple independent queries. Detect a concurrent rebind or structure replacement.
        require(boundSourceId(id) == sourceId && Objects.equals(papers.currentVersion(id), version),
                "原卷结构版本或来源绑定已变化");
        return new Origin(Long.toString(id), version, Long.toString(sourceId), source.getRowVersion().toString(),
                source.getTitle(), source.getSubject(), grade, exam == null ? null : exam.getTerm(),
                exam == null ? null : exam.getAcademicYearStart(), year, purpose, basis,
                exam == null ? null : exam.getPaperNature(), source.getAuthenticityStatus(), regions,
                originals, List.copyOf(positions), importArchive);
    }

    private long boundSourceId(long id) {
        var links = materials.selectReferences(id);
        require(links.size() == 1 && links.get(0).getSourceId() != null, "缺少唯一原卷来源");
        return links.get(0).getSourceId();
    }

    private void requireReadableOriginal(Long assetId) {
        var asset = readReadyAsset(assetId);
        if (!"SOURCE_ORIGINAL".equals(asset.getPurpose()) && !"PRODUCT_ORIGINAL".equals(asset.getPurpose())) {
            throw new ServiceException("来源和成品须引用原件资产，题图或导入中间文件不能作为原件", 400);
        }
    }

    private KbAsset readReadyAsset(Long assetId) {
        // Write-side guards lock the asset row. A provenance snapshot reads the same state without taking a write lock.
        var asset = assets.getAsset(assetId);
        if (!"READY".equals(asset.getStatus())) {
            throw new ServiceException("文件尚未就绪或已删除");
        }
        return asset;
    }

    private static <T> T consistent(T legacy, T current, String field) {
        boolean absent = legacy == null || legacy.toString().isBlank();
        if (current == null || current.toString().isBlank()) return absent ? null : legacy;
        require(absent || current.equals(legacy), "卷源目录与考试信息的" + field + "冲突");
        return current;
    }

    private List<Region> regions(KbSource source) {
        List<Region> result = new ArrayList<>();
        if (source.getRegions() == null) return List.of();
        for (KbRegionLink r : source.getRegions()) {
            result.add(new Region(r.getRole(), r.getRegionCode(), r.getFullName(), "CATALOG"));
        }
        if (result.size() == 1 && "APPLICABLE".equals(result.get(0).role())) {
            String parent = result.get(0).code();
            String city = source.getRegions().get(0).getName();
            if (blank(parent) || blank(city)) return List.copyOf(result);
            var named = catalog.regions(parent, null).stream()
                    .filter(r -> "0".equals(r.getStatus()) && !blank(r.getName())
                            && parent.equals(r.getParentCode()) && !blank(r.getRegionCode())
                            && source.getTitle().contains(city + r.getName())).toList();
            if (named.size() == 1) {
                var region = named.get(0);
                result.add(new Region("ORIGIN", region.getRegionCode(), region.getFullName(), "TITLE"));
            }
        }
        return List.copyOf(result);
    }

    private static List<CompositionRules.Slot> slots(JSONObject version) {
        require(version != null && "EXAM".equals(version.getString("type")), "该结构不是试卷");
        return CompositionRules.orderedSlots(CompositionRules.validate(version, false));
    }

    // Old imports can carry a snapshot unavailable in the v2 update body. Preserve a pointer, not the raw importer payload.
    private Archive archive(long id, int version, JSONObject body, List<CompositionRules.Slot> now) {
        int imported = version;
        if (!body.containsKey("sourceSnapshot") && version > 1) {
            var first = JSON.parseObject(papers.version(id, 1));
            if (first == null || !first.containsKey("sourceSnapshot") ||
                    !Objects.equals(first.getString("title"), body.getString("title"))) return null;
            var old = slots(first);
            if (old.size() != now.size()) return null;
            for (int i = 0; i < now.size(); i++) {
                if (!old.get(i).key().equals(now.get(i).key()) || old.get(i).questionId() != now.get(i).questionId())
                    return null;
            }
            body = first;
            imported = 1;
        }
        var archive = body.getJSONObject("sourceSnapshot");
        String sha = archive == null ? null : archive.getString("snapshotSha256");
        return sha != null && sha.matches("[0-9a-f]{64}") ? new Archive(imported, sha) : null;
    }

    private static boolean blank(String s) { return s == null || s.isBlank(); }
    private static void require(boolean ok, String message) {
        if (!ok) throw new ServiceException(message, 409);
    }
}
