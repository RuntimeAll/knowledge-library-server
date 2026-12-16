package com.ruoyi.knowledge.service.impl;

import static com.ruoyi.knowledge.service.impl.KnowledgeRules.changed;
import static com.ruoyi.knowledge.service.impl.KnowledgeRules.found;
import static com.ruoyi.knowledge.service.impl.KnowledgeRules.ids;
import static com.ruoyi.knowledge.service.impl.KnowledgeRules.text;
import static com.ruoyi.knowledge.service.impl.KnowledgeRules.unreferenced;
import static com.ruoyi.knowledge.service.impl.KnowledgeRules.version;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.domain.KbOutline;
import com.ruoyi.knowledge.domain.KbOutlineNode;
import com.ruoyi.knowledge.domain.dto.KbOutlineCoverageUpdate;
import com.ruoyi.knowledge.dto.KbOutlineNodeKp;
import com.ruoyi.knowledge.mapper.KbKpMapper;
import com.ruoyi.knowledge.mapper.KbOutlineMapper;
import com.ruoyi.knowledge.review.KbOutlineVerification;
import com.ruoyi.knowledge.review.KbOutlineNodeChange;
import com.ruoyi.knowledge.mapper.KbOutlineNodeMapper;
import com.ruoyi.knowledge.service.IKbOutlineService;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.Objects;
import java.util.Set;

@Service
public class KbOutlineServiceImpl implements IKbOutlineService {
    private static final String UNASSESSED = "UNASSESSED";
    private static final String PARTIAL = "PARTIAL";
    private static final String COMPLETE = "COMPLETE";
    private static final String EMPTY = "EMPTY";
    private static final int COVERAGE_NOTE_MAX = 1000;
    private final KbOutlineMapper mapper;
    private final KbOutlineNodeMapper nodes;
    private final KbKpMapper points;
    private final KnowledgeDictionary dictionary;

    public KbOutlineServiceImpl(
            KbOutlineMapper mapper, KbOutlineNodeMapper nodes, KbKpMapper points, KnowledgeDictionary dictionary) {
        this.mapper = mapper;
        this.nodes = nodes;
        this.points = points;
        this.dictionary = dictionary;
    }

    public List<KbOutline> list(KbOutline query) {
        if (query.getCoverageStatus() != null && !query.getCoverageStatus().isEmpty())
            KnowledgeRules.choice(query.getCoverageStatus(), null, EMPTY, UNASSESSED, PARTIAL, COMPLETE);
        List<KbOutline> page = mapper.selectList(query);
        page.forEach(KbOutlineServiceImpl::projectEmptyCoverage);
        return page;
    }

    public com.ruoyi.knowledge.domain.dto.KbOutlineOptions options() {
        return TextbookOptions.options(mapper.selectTextbookVersions());
    }

    @Transactional(readOnly = true)
    public KbOutline get(Long id) {
        KbOutline data = found(mapper.selectById(id));
        KbOutlineNode query = new KbOutlineNode();
        query.setOutlineId(id);
        List<KbOutlineNode> values = nodes.selectList(query);
        if (!values.isEmpty()) {
            List<Long> nodeIds = values.stream().map(KbOutlineNode::getId).toList();
            Map<Long, List<Long>> kpIds = nodes.selectKpsForNodes(nodeIds).stream()
                    .collect(Collectors.groupingBy(KbOutlineNodeKp::getNodeId,
                            Collectors.mapping(KbOutlineNodeKp::getKpId, Collectors.toList())));
            values.forEach(n -> n.setKpIds(kpIds.getOrDefault(n.getId(), List.of())));
        }
        data.setNodes(values);
        data.setNodeCount((long) values.size());
        projectEmptyCoverage(data);
        return data;
    }

    @com.ruoyi.knowledge.review.KbQualityWrite(dependency = "NONE")
    @Transactional
    public KbOutline create(KbOutline data) {
        data.setId(null);
        points.lockGraph();
        validate(data);
        mapper.insert(data);
        return get(data.getId());
    }

    @com.ruoyi.knowledge.review.KbQualityWrite(dependency = "OUTLINE")
    @Transactional
    public KbOutline update(KbOutline data) {
        points.lockGraph();
        KbOutline current = found(mapper.lockById(data.getId()));
        version(data.getRowVersion(), current.getRowVersion());
        data.setTextbookVersion(TextbookOptions.normalizeVersion(data.getTextbookVersion()));
        if (KbOutlineVerification.completes(current, data)) {
            validate(data);
            changed(mapper.completeVerification(data));
            return get(data.getId());
        }
        if (catalogIdentityChanged(current, data))
            unreferenced(mapper.countCatalogReferences(data.getId()), "教材已被来源或成品引用，不能改变教材身份");
        if ((points.countOutlinePoints(data.getId()) > 0 || mapper.countNodes(data.getId()) > 0)
                && (!Objects.equals(current.getSubject(), data.getSubject())
                    || !Objects.equals(current.getCatalogKind(), data.getCatalogKind())))
            throw new ServiceException("大纲已有考点，不能改变科目或目录类型", 409);
        boolean evidenceChanged = textbookIdentityChanged(current, data);
        if ("CONFIRMED".equals(current.getStatus()) && evidenceChanged) data.setStatus("DRAFT");
        validate(data);
        data.setCoverageStatus(current.getCoverageStatus());
        data.setCoverageNote(current.getCoverageNote());
        data.setCoverageVersion(current.getCoverageVersion());
        if (!"CONFIRMED".equals(data.getStatus())) resetCompleteCoverage(data);
        changed(mapper.update(data));
        return get(data.getId());
    }

    @com.ruoyi.knowledge.review.KbQualityWrite(dependency = "NONE")
    @Transactional
    public KbOutline updateCoverage(KbOutlineCoverageUpdate data, String actor) {
        if (data.id() == null || data.id() <= 0) throw new ServiceException("大纲编号无效", 400);
        String coverageStatus = KnowledgeRules.choice(data.coverageStatus(), null, UNASSESSED, PARTIAL, COMPLETE);
        KbOutline current = found(mapper.lockById(data.id()));
        version(data.rowVersion(), current.getRowVersion());
        version(data.coverageVersion(), current.getCoverageVersion());
        if (!"TEXTBOOK".equals(current.getCatalogKind()))
            throw new ServiceException("只有教材分册可以登记目录覆盖情况", 400);
        String note = data.coverageNote() == null ? current.getCoverageNote() : data.coverageNote().strip();
        if (note != null && note.length() > COVERAGE_NOTE_MAX)
            throw new ServiceException("覆盖说明过长", 400);
        if (!UNASSESSED.equals(coverageStatus)) {
            text(note, "目录覆盖说明", COVERAGE_NOTE_MAX);
            if (mapper.countNodes(data.id()) == 0)
                throw new ServiceException("尚无章节，不能标为部分录入或完整", 400);
        }
        if (COMPLETE.equals(coverageStatus)) {
            if (!"CONFIRMED".equals(current.getStatus()))
                throw new ServiceException("先核对教材目录，再确认覆盖完整", 400);
            text(current.getCatalogSource(), "教材目录核对依据", 1000);
        }
        if (!Objects.equals(coverageStatus, current.getCoverageStatus()) || !Objects.equals(note, current.getCoverageNote())) {
            current.setCoverageStatus(coverageStatus);
            current.setCoverageNote(note);
            current.setUpdateBy(actor);
            changed(mapper.updateCoverage(current));
        }
        return get(data.id());
    }

    @com.ruoyi.knowledge.review.KbQualityWrite(dependency = "NONE")
    @Transactional
    public void delete(Long[] values) {
        points.lockGraph();
        for (Long id : values) {
            found(mapper.lockById(id));
            unreferenced(mapper.countCatalogReferences(id), "教材大纲仍被来源或成品引用");
            unreferenced(points.countOutlinePoints(id), "教材大纲仍挂有考点");
            unreferenced(mapper.countNodes(id), "大纲仍有章节，请先清空章节");
            mapper.deleteById(id);
        }
    }

    @com.ruoyi.knowledge.review.KbQualityWrite(dependency = "OUTLINE")
    @Transactional
    public KbOutlineNode createNode(KbOutlineNode data) {
        points.lockGraph();
        KbOutline outline = found(mapper.lockById(data.getOutlineId()));
        validateNode(data);
        nodes.insert(data);
        saveKps(data);
        touchLinkedTextbookPoints(outline, new KbOutlineNodeChange.Links(ids(data.getKpIds()), List.of()),
                data.getCreateBy());
        invalidateConfirmation(outline);
        return node(data.getId());
    }

    @com.ruoyi.knowledge.review.KbQualityWrite(dependency = "OUTLINE")
    @Transactional
    public KbOutlineNode updateNode(KbOutlineNode data) {
        // Serialize the tree before any consistent read creates an RR snapshot.
        points.lockGraph();
        KbOutline outline = found(mapper.lockById(data.getOutlineId()));
        KbOutlineNode old = found(nodes.lockById(data.getId()));
        if (!Objects.equals(old.getOutlineId(), data.getOutlineId()))
            throw new ServiceException("不能跨大纲移动章节", 400);
        version(data.getRowVersion(), old.getRowVersion());
        if (!Objects.equals(old.getParentId(), data.getParentId()))
            unreferenced(mapper.countNodeCatalogReferences(data.getId()), "章节已被来源或成品引用，不能改变层级位置");
        validateNode(data);
        boolean sameStructure = KbOutlineNodeChange.sameStructure(old, data);
        List<Long> requested = data.getKpIds() == null ? null : ids(data.getKpIds());
        List<Long> current = requested == null ? List.of() : nodes.selectKpIds(data.getId());
        var links = KbOutlineNodeChange.links(current, requested);
        changed(nodes.update(data));
        if (sameStructure) {
            mapper.preserveNodeReviewStamp(data.getOutlineId(), data.getId(), old.getRowVersion());
            if (!links.removed().isEmpty()) {
                nodes.deleteKpLinks(data.getId(), links.removed());
            }
            saveKps(data, links.added(), false);
        } else {
            mapper.clearNodeReviewStamp(data.getOutlineId(), data.getId());
            saveKps(data);
            invalidateConfirmation(outline);
        }
        touchLinkedTextbookPoints(outline, links, data.getUpdateBy());
        return node(data.getId());
    }

    @com.ruoyi.knowledge.review.KbQualityWrite(dependency = "NODE")
    @Transactional
    public void deleteNode(Long id) {
        points.lockGraph();
        KbOutlineNode data = found(nodes.selectById(id));
        KbOutline outline = found(mapper.lockById(data.getOutlineId()));
        unreferenced(nodes.countChildren(id), "章节仍有子章节");
        unreferenced(mapper.countNodeCatalogReferences(id), "章节仍被来源或成品引用");
        if (!nodes.selectKpIds(id).isEmpty()) throw new ServiceException("章节仍挂有考点，请先解除", 409);
        nodes.deleteById(id);
        invalidateConfirmation(outline);
    }

    private KbOutlineNode node(Long id) {
        KbOutlineNode data = found(nodes.selectById(id));
        data.setKpIds(nodes.selectKpIds(id));
        return data;
    }

    private void validateNode(KbOutlineNode data) {
        data.setTitle(text(data.getTitle(), "章节标题", 200));
        if (data.getParentId() != null && data.getParentId() == 0) data.setParentId(null);
        Long ancestor = data.getParentId();
        Set<Long> seen = new HashSet<>();
        while (ancestor != null) {
            if (ancestor.equals(data.getId()) || !seen.add(ancestor))
                throw new ServiceException("章节关系不能形成循环", 409);
            KbOutlineNode parent = found(nodes.selectById(ancestor));
            if (!Objects.equals(parent.getOutlineId(), data.getOutlineId()))
                throw new ServiceException("父章节须属于同一大纲", 400);
            ancestor = parent.getParentId();
        }
        if (data.getSortOrder() == null) data.setSortOrder(0);
    }

    private void validate(KbOutline data) {
        data.setTitle(text(data.getTitle(), "大纲标题", 200));
        data.setCatalogKind(KnowledgeRules.choice(data.getCatalogKind(), "TEXTBOOK", "TEXTBOOK", "MATERIAL_COVERAGE"));
        data.setStatus(KnowledgeRules.choice(data.getStatus(), "DRAFT", "DRAFT", "CONFIRMED", "RETIRED"));
        dictionary.validate("kb_outline_kind", data.getCatalogKind(), "目录类型");
        dictionary.validate("kb_outline_status", data.getStatus(), "目录状态");
        dictionary.validate("kb_subject", data.getSubject(), "科目");
        data.setTextbookVersion(TextbookOptions.normalizeVersion(data.getTextbookVersion()));
        TextbookOptions.validate(data.getGrade(), data.getTerm());
        if ("TEXTBOOK".equals(data.getCatalogKind())) {
            text(data.getSubject(), "科目", 30);
            text(data.getTextbookVersion(), "教材版本", 40);
            text(data.getGrade(), "年级", 20);
            text(data.getTerm(), "学期", 20);
            if (data.getEdition() != null) data.setEdition(data.getEdition().strip());
            if (mapper.countMatchingTextbook(data) > 0)
                throw new ServiceException("统一课程大纲中已有相同教材分支，请在已有分支补充章节", 409);
            if ("CONFIRMED".equals(data.getStatus())) {
                text(data.getEdition(), "修订年份或ISBN", 100);
                text(data.getCatalogSource(), "教材目录核对依据", 1000);
                if (data.getId() == null || mapper.countNodes(data.getId()) == 0)
                    throw new ServiceException("教材目录尚无章节，不能确认", 400);
            }
        }
        if (data.getEdition() != null && data.getEdition().length() > 100
                || data.getCatalogSource() != null && data.getCatalogSource().length() > 1000)
            throw new ServiceException("教材版本说明或核对依据过长", 400);
    }

    private void saveKps(KbOutlineNode data) {
        if (data.getKpIds() == null) return;
        saveKps(data, ids(data.getKpIds()), true);
    }

    private void saveKps(KbOutlineNode data, List<Long> wanted, boolean replace) {
        if (wanted.isEmpty() && !replace) {
            return;
        }
        KbOutline outline = found(mapper.selectById(data.getOutlineId()));
        for (Long id : wanted) {
            var kp = found(points.lockById(id));
            if ("TEXTBOOK".equals(outline.getCatalogKind())) {
                if (!Objects.equals(outline.getSubject(), kp.getSubject()))
                    throw new ServiceException("章节和考点的科目必须一致", 400);
                points.insertOutline(id, outline.getId());
            }
        }
        if (replace) {
            nodes.deleteKps(data.getId());
        }
        for (Long id : wanted) {
            nodes.insertKp(data.getId(), id);
        }
    }

    private void touchLinkedTextbookPoints(KbOutline outline, KbOutlineNodeChange.Links links, String actor) {
        if ("TEXTBOOK".equals(outline.getCatalogKind())) {
            var affected = java.util.stream.Stream.concat(links.added().stream(), links.removed().stream())
                    .sorted().toList();
            if (!affected.isEmpty()) {
                points.touchRelations(affected, actor);
            }
        }
    }

    private void invalidateConfirmation(KbOutline outline) {
        if ("CONFIRMED".equals(outline.getStatus())) {
            outline.setStatus("DRAFT");
            resetCompleteCoverage(outline);
            changed(mapper.update(outline));
        }
    }

    private static void projectEmptyCoverage(KbOutline outline) {
        if (Objects.equals(0L, outline.getNodeCount())) outline.setCoverageStatus(EMPTY);
    }

    private static void resetCompleteCoverage(KbOutline outline) {
        if (COMPLETE.equals(outline.getCoverageStatus())) {
            outline.setCoverageStatus(UNASSESSED);
            outline.setCoverageNote("教材目录或核对依据有变动，待重新核对全册。");
            outline.setCoverageVersion(outline.getCoverageVersion() + 1);
        }
    }

    private boolean textbookIdentityChanged(KbOutline old, KbOutline updated) {
        return !Objects.equals(old.getTextbookVersion(), updated.getTextbookVersion())
                || !Objects.equals(old.getGrade(), updated.getGrade())
                || !Objects.equals(old.getTerm(), updated.getTerm())
                || !Objects.equals(old.getEdition(), updated.getEdition())
                || !Objects.equals(old.getCatalogSource(), updated.getCatalogSource())
                || !Objects.equals(old.getSubject(), updated.getSubject())
                || !Objects.equals(old.getCatalogKind(), updated.getCatalogKind());
    }

    private boolean catalogIdentityChanged(KbOutline old, KbOutline updated) {
        return !Objects.equals(old.getTextbookVersion(), updated.getTextbookVersion())
                || !Objects.equals(old.getGrade(), updated.getGrade())
                || !Objects.equals(old.getTerm(), updated.getTerm())
                || !Objects.equals(old.getEdition(), updated.getEdition())
                || !Objects.equals(old.getSubject(), updated.getSubject())
                || !Objects.equals(old.getCatalogKind(), updated.getCatalogKind());
    }
}
