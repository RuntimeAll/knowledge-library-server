package com.ruoyi.knowledge.service.impl;

import static com.ruoyi.knowledge.service.impl.KnowledgeRules.changed;
import static com.ruoyi.knowledge.service.impl.KnowledgeRules.found;
import static com.ruoyi.knowledge.service.impl.KnowledgeRules.ids;
import static com.ruoyi.knowledge.service.impl.KnowledgeRules.text;
import static com.ruoyi.knowledge.service.impl.KnowledgeRules.unreferenced;
import static com.ruoyi.knowledge.service.impl.KnowledgeRules.version;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.domain.KbKp;
import com.ruoyi.knowledge.domain.KbKpEdge;
import com.ruoyi.knowledge.domain.KbQuestionKp;
import com.ruoyi.knowledge.domain.KbOutline;
import com.ruoyi.knowledge.domain.KbOutlineNode;
import com.ruoyi.knowledge.dto.KbKpChapterBindingPatch;
import com.ruoyi.knowledge.dto.KbKpOutlineBinding;
import com.ruoyi.knowledge.dto.KbKpOutlineRow;
import com.ruoyi.knowledge.dto.KbKpName;
import com.ruoyi.knowledge.mapper.KbKpMapper;
import com.ruoyi.knowledge.mapper.KbOutlineMapper;
import com.ruoyi.knowledge.service.IKbKpService;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** 考点维护及嵌套/组合查询语义。 */
@Service
public class KbKpServiceImpl implements IKbKpService {
    private final KbKpMapper mapper;
    private final KbOutlineMapper outlines;
    private final KnowledgeDictionary dictionary;

    public KbKpServiceImpl(KbKpMapper mapper, KbOutlineMapper outlines, KnowledgeDictionary dictionary) {
        this.mapper = mapper;
        this.outlines = outlines;
        this.dictionary = dictionary;
    }

    public List<KbKp> list(KbKp query) {
        if (query.getChapterIssue() != null && !Set.of("MISSING", "CONFLICT", "NEEDS_REVIEW").contains(query.getChapterIssue())) {
            throw new ServiceException("chapterIssue 无效", 400);
        }
        if (Boolean.TRUE.equals(query.getMissingChapter()) && (query.getOutlineId() == null || query.getOutlineId() <= 0))
            throw new ServiceException("待挂章节查询须指定教材分册", 400);
        List<KbKp> page = mapper.selectList(query);
        if (page.isEmpty()) return page;
        List<Long> ids = page.stream().map(KbKp::getId).toList();
        Map<Long, List<KbKpOutlineRow>> bindings = mapper.selectOutlineRowsForKps(ids).stream()
                .collect(Collectors.groupingBy(KbKpOutlineRow::getKpId));
        for (KbKp point : page) {
            List<KbKpOutlineRow> rows = bindings.getOrDefault(point.getId(), List.of());
            point.setOutlineIds(rows.stream().map(KbKpOutlineRow::getOutlineId).distinct().toList());
            point.setOutlineBindings(rows.stream().map(KbKpOutlineRow::getBinding)
                    .filter(java.util.Objects::nonNull).toList());
        }
        attachHierarchy(page);
        return page;
    }

    public List<KbKp> getMany(List<Long> ids) {
        if (ids == null || ids.isEmpty()) { return List.of(); }
        if (ids.size() > 2000) { throw new ServiceException("考点批查最多2000项", 400); }
        List<KbKp> rows = mapper.selectByIds(ids.stream().distinct().toList());
        Map<Long, List<KbKpOutlineRow>> bindings = mapper.selectOutlineRowsForKps(ids).stream().collect(Collectors.groupingBy(KbKpOutlineRow::getKpId));
        for (KbKp point : rows) {
            List<KbKpOutlineRow> links = bindings.getOrDefault(point.getId(), List.of());
            point.setOutlineIds(links.stream().map(KbKpOutlineRow::getOutlineId).distinct().toList());
            point.setOutlineBindings(links.stream().map(KbKpOutlineRow::getBinding).filter(java.util.Objects::nonNull).toList());
        }
        attachHierarchy(rows);
        return rows;
    }

    public List<KbKpName> names(List<Long> ids) {
        if (ids == null || ids.isEmpty() || ids.size() > 200)
            throw new ServiceException("每次查询须提供 1 至 200 个考点 ID", 400);
        if (ids.stream().anyMatch(id -> id == null || id <= 0))
            throw new ServiceException("考点 ID 必须为正整数", 400);
        List<Long> distinctIds = ids.stream().distinct().toList();
        Map<Long, KbKpName> names = mapper.selectNames(distinctIds).stream()
                .collect(Collectors.toMap(KbKpName::getId, name -> name));
        return distinctIds.stream().map(names::get).filter(java.util.Objects::nonNull).toList();
    }

    public KbKp get(Long id) {
        KbKp item = found(mapper.selectById(id));
        attachOutlines(item);
        attachHierarchy(List.of(item));
        item.setChapterIssues(mapper.selectChapterIssues(id));
        List<KbKpEdge> edges = mapper.outgoingEdges(id);
        item.setNestedIds(
                edges.stream()
                        .filter(e -> "NEST".equals(e.getKind()))
                        .map(KbKpEdge::getToKpId)
                        .toList());
        item.setComponentIds(
                edges.stream()
                        .filter(e -> "COMBINE".equals(e.getKind()))
                        .map(KbKpEdge::getToKpId)
                        .toList());
        return item;
    }

    @com.ruoyi.knowledge.review.KbQualityWrite(dependency = "KP_CREATE")
    @Transactional
    public KbKp create(KbKp data) {
        data.setId(null);
        mapper.lockGraph();
        validate(data);
        List<Long> matches = mapper.lockDuplicateCandidates(data.getSubject(), data.getName(), data.getDescription());
        if (!matches.isEmpty()) {
            throw new ServiceException("同学科已有同名或相同说明的考点 " + matches + "，请核对语义后复用或补充能区分概念的信息", 409);
        }
        List<Long> previousOutlines = List.of();
        ChapterChanges chapters = chapterChanges(data, previousOutlines);
        mapper.insert(data);
        saveOutlines(data, previousOutlines, chapters, data.getCreateBy());
        relations(data);
        return get(data.getId());
    }

    @com.ruoyi.knowledge.review.KbQualityWrite(dependency = "KP")
    @Transactional
    public KbKp update(KbKp data) {
        mapper.lockGraph();
        KbKp current = found(mapper.lockById(data.getId()));
        version(data.getRowVersion(), current.getRowVersion());
        if (data.getSubject() == null) data.setSubject(current.getSubject());
        List<Long> previousOutlines = mapper.selectOutlineIds(data.getId());
        if (data.getOutlineIds() == null) data.setOutlineIds(previousOutlines);
        validate(data);
        ChapterChanges chapters = chapterChanges(data, previousOutlines);
        changed(mapper.update(data));
        saveOutlines(data, previousOutlines, chapters, data.getUpdateBy());
        relations(data);
        return get(data.getId());
    }

    @com.ruoyi.knowledge.review.KbQualityWrite(dependency = "NONE")
    @Transactional
    public void delete(Long[] values) {
        mapper.lockGraph();
        for (Long id : values) {
            found(mapper.lockById(id));
            unreferenced(mapper.countReferences(id), "考点仍被题目、大纲、专项或其他考点引用");
            mapper.deleteEdges(id);
            mapper.deleteOutlines(id);
            mapper.deleteById(id);
        }
    }

    private void validate(KbKp data) {
        data.setName(text(data.getName(), "考点名称", 200));
        if (data.getDescription() == null) data.setDescription("");
        data.setSubject(text(data.getSubject(), "科目", 30));
        dictionary.validate("kb_subject", data.getSubject(), "科目");
        data.setOutlineIds(ids(data.getOutlineIds()));
        if (data.getOutlineIds().isEmpty()) throw new ServiceException("考点必须挂载至少一个教材大纲", 400);
        for (Long id : data.getOutlineIds().stream().sorted().toList()) {
            KbOutline outline = found(outlines.lockById(id));
            if (!"TEXTBOOK".equals(outline.getCatalogKind()))
                throw new ServiceException("考点须挂教材大纲，资料覆盖目录不能替代教材", 400);
            if (!java.util.Objects.equals(outline.getSubject(), data.getSubject()))
                throw new ServiceException("考点与教材大纲的科目必须一致", 400);
        }
        if (data.getId() != null && mapper.countMismatchedQuestions(data.getId(), data.getSubject()) > 0)
            throw new ServiceException("已有不同科目的内容引用此考点，不能变更科目", 409);
        if (data.getId() != null) {
            for (KbKpEdge edge : mapper.selectEdges()) {
                Long other = data.getId().equals(edge.getFromKpId()) ? edge.getToKpId()
                        : data.getId().equals(edge.getToKpId()) ? edge.getFromKpId() : null;
                if (other != null && !java.util.Objects.equals(found(mapper.selectById(other)).getSubject(), data.getSubject()))
                    throw new ServiceException("已有嵌套或组合关系的考点必须保持同一科目", 409);
            }
        }
    }

    private void attachOutlines(KbKp data) {
        data.setOutlineIds(mapper.selectOutlineIds(data.getId()));
        data.setOutlineBindings(mapper.selectOutlineBindings(data.getId()));
    }

    private void attachHierarchy(List<KbKp> items) {
        if (items.isEmpty()) {
            return;
        }
        Map<Long, KbKpMapper.Position> positions = mapper.hierarchyForPage(items.stream().map(KbKp::getId).toList())
                .stream().collect(Collectors.toMap(KbKpMapper.Position::id, position -> position));
        for (KbKp item : items) {
            var position = positions.get(item.getId());
            item.setParentId(position == null ? 0L : position.parentId());
            item.setRootId(position == null ? item.getId() : position.rootId());
            item.setRootName(position == null ? item.getName() : position.rootName());
            item.setDepth(position == null ? 1 : position.depth());
        }
    }

    private void saveOutlines(KbKp data, List<Long> previousOutlines, ChapterChanges chapters, String actor) {
        if (!chapters.removed().isEmpty()) {
            mapper.deleteChapterLinks(data.getId(), chapters.removed());
        }
        for (Long old : previousOutlines) {
            if (!data.getOutlineIds().contains(old)) {
                if (mapper.countChapterLinks(data.getId(), old) > 0)
                    throw new ServiceException("考点仍挂在该教材章节下，请先解除章节关系", 409);
                mapper.deleteOutline(data.getId(), old);
            }
        }
        for (Long id : data.getOutlineIds()) mapper.insertOutline(data.getId(), id);
        if (!chapters.added().isEmpty()) {
            mapper.insertChapterLinks(data.getId(), chapters.added());
        }
        if (!chapters.affectedNodes().isEmpty()) {
            // A link-only change must stale the chapter editor while preserving unrelated approval facts.
            for (KbOutlineNode node : chapters.affectedNodes()) {
                outlines.preserveNodeReviewStamp(node.getOutlineId(), node.getId(), node.getRowVersion());
            }
            mapper.touchChapterNodes(chapters.affectedNodes().stream().map(KbOutlineNode::getId).toList(), actor);
        }
    }

    private record ChapterChanges(List<Long> added, List<Long> removed, List<KbOutlineNode> affectedNodes) {}

    private ChapterChanges chapterChanges(KbKp data, List<Long> previousOutlines) {
        List<KbKpChapterBindingPatch> patches = data.getChapterBindings();
        if (patches == null || patches.isEmpty()) {
            return new ChapterChanges(List.of(), List.of(), List.of());
        }

        Set<Long> selectedOutlines = new HashSet<>(data.getOutlineIds());
        Set<Long> seen = new HashSet<>();
        for (KbKpChapterBindingPatch patch : patches) {
            if (patch == null || patch.outlineId() == null || patch.outlineId() <= 0
                    || !seen.add(patch.outlineId()) || patch.nodeIds() == null) {
                throw new ServiceException("章节绑定须指定唯一大纲及章节列表", 400);
            }
            if (!selectedOutlines.contains(patch.outlineId())
                    && !(patch.nodeIds().isEmpty() && previousOutlines.contains(patch.outlineId()))) {
                throw new ServiceException("章节绑定须属于当前选择的教材大纲", 400);
            }
            ids(patch.nodeIds());
        }
        Map<Long, List<Long>> currentChapters = data.getId() == null ? Map.of()
                : mapper.selectOutlineBindings(data.getId()).stream()
                        .filter(binding -> binding.getNodeId() != null && seen.contains(binding.getOutlineId()))
                        .collect(Collectors.groupingBy(KbKpOutlineBinding::getOutlineId,
                                Collectors.mapping(KbKpOutlineBinding::getNodeId, Collectors.toList())));
        List<Long> nodeIds = Stream.concat(patches.stream().flatMap(patch -> patch.nodeIds().stream()),
                currentChapters.values().stream().flatMap(List::stream)).distinct().sorted().toList();
        Map<Long, KbOutlineNode> nodes = nodeIds.isEmpty() ? Map.of() : mapper.selectChapterNodes(nodeIds).stream()
                .collect(Collectors.toMap(KbOutlineNode::getId, node -> node));
        List<Long> added = new ArrayList<>();
        List<Long> removed = new ArrayList<>();
        for (KbKpChapterBindingPatch patch : patches) {
            if (patch.nodeIds().stream().map(nodes::get)
                    .anyMatch(node -> node == null || !Objects.equals(patch.outlineId(), node.getOutlineId()))) {
                throw new ServiceException("章节不存在或不属于指定教材大纲", 400);
            }
            List<Long> current = currentChapters.getOrDefault(patch.outlineId(), List.of());
            Set<Long> requested = new HashSet<>(patch.nodeIds());
            Set<Long> existing = new HashSet<>(current);
            patch.nodeIds().stream().filter(node -> !existing.contains(node)).forEach(added::add);
            current.stream().filter(node -> !requested.contains(node)).forEach(removed::add);
        }
        List<KbOutlineNode> affectedNodes = Stream.concat(added.stream(), removed.stream()).map(nodes::get)
                .sorted(Comparator.comparing(KbOutlineNode::getOutlineId).thenComparing(KbOutlineNode::getId)).toList();
        return new ChapterChanges(added, removed, affectedNodes);
    }

    private void relations(KbKp data) {
        if (data.getNestedIds() == null && data.getComponentIds() == null && data.getParentId() == null) return;
        List<KbKpEdge> previous = mapper.selectEdges();
        List<KbKpEdge> outgoing = previous.stream().filter(e -> data.getId().equals(e.getFromKpId())).toList();
        List<Long> nested =
                ids(data.getNestedIds() == null ? outgoing.stream().filter(e -> "NEST".equals(e.getKind())).map(KbKpEdge::getToKpId).toList() : data.getNestedIds());
        List<Long> combined =
                ids(
                        data.getComponentIds() == null
                                ? outgoing.stream().filter(e -> "COMBINE".equals(e.getKind())).map(KbKpEdge::getToKpId).toList()
                                : data.getComponentIds());
        if (combined.size() == 1 || combined.size() > 32)
            throw new ServiceException("组合考点需要2至32个组成项", 400);
        List<KbKpEdge> edges =
                new ArrayList<>(
                        previous.stream()
                                .filter(e -> !data.getId().equals(e.getFromKpId()))
                                .toList());
        for (String kind : List.of("NEST", "COMBINE"))
            for (Long target : (kind.equals("NEST") ? nested : combined)) {
                KbKp targetPoint = found(mapper.selectById(target));
                if (!java.util.Objects.equals(targetPoint.getSubject(), data.getSubject()))
                    throw new ServiceException("嵌套或组合考点的科目必须一致", 400);
                if (target.equals(data.getId())) throw new ServiceException("考点不能关联自身", 400);
                KbKpEdge edge = new KbKpEdge();
                edge.setFromKpId(data.getId());
                edge.setToKpId(target);
                edge.setKind(kind);
                edges.add(edge);
            }
        if (data.getParentId() != null) {
            if (data.getParentId() < 0 || data.getParentId().equals(data.getId()))
                throw new ServiceException("父考点必须为其他考点，顶级使用0", 400);
            edges.removeIf(e -> "NEST".equals(e.getKind()) && data.getId().equals(e.getToKpId()));
            if (data.getParentId() != 0) {
                KbKp parent = found(mapper.selectById(data.getParentId()));
                if (!java.util.Objects.equals(parent.getSubject(), data.getSubject()))
                    throw new ServiceException("父子考点的科目必须一致", 400);
                KbKpEdge edge = new KbKpEdge();
                edge.setFromKpId(parent.getId()); edge.setToKpId(data.getId()); edge.setKind("NEST");
                edges.add(edge);
            }
        }
        KbKpHierarchy.parents(edges);
        ensureAcyclic(edges);
        Set<EdgeKey> oldKeys = new HashSet<>(), newKeys = new HashSet<>();
        previous.forEach(e -> oldKeys.add(key(e))); edges.forEach(e -> newKeys.add(key(e)));
        Set<Long> affected = new HashSet<>();
        for (KbKpEdge edge : previous) if (!newKeys.contains(key(edge))) {
            mapper.deleteEdge(edge); affected.add(edge.getFromKpId()); affected.add(edge.getToKpId());
        }
        for (KbKpEdge edge : edges) if (!oldKeys.contains(key(edge))) {
            mapper.insertEdge(edge); affected.add(edge.getFromKpId()); affected.add(edge.getToKpId());
        }
        affected.remove(data.getId());
        if (!affected.isEmpty()) mapper.touchRelations(affected.stream().sorted().toList(),
                data.getUpdateBy() == null ? data.getCreateBy() : data.getUpdateBy());
    }

    private record EdgeKey(Long from, Long to, String kind) {}
    private static EdgeKey key(KbKpEdge edge) { return new EdgeKey(edge.getFromKpId(), edge.getToKpId(), edge.getKind()); }

    public static void ensureAcyclic(List<KbKpEdge> edges) {
        KbKpHierarchy.topological(edges);
    }

    public Set<Long> matchingQuestionIds(Long id, boolean expand) {
        found(mapper.selectById(id));
        return match(id, expand, mapper.selectEdges(), mapper.selectQuestionPoints());
    }

    public static Set<Long> match(
            Long id, boolean expand, List<KbKpEdge> edges, List<KbQuestionKp> links) {
        ensureAcyclic(edges);
        Map<Long, Set<Long>> direct = new HashMap<>();
        for (KbQuestionKp link : links)
            direct.computeIfAbsent(link.getKpId(), k -> new HashSet<>()).add(link.getQuestionId());
        if (!expand) return new HashSet<>(direct.getOrDefault(id, Set.of()));
        List<Long> order = KbKpHierarchy.topological(edges);
        Map<Long, List<KbKpEdge>> outgoing = new HashMap<>();
        edges.forEach(e -> outgoing.computeIfAbsent(e.getFromKpId(), k -> new ArrayList<>()).add(e));
        Map<Long, Set<Long>> memo = new HashMap<>();
        for (int index = order.size() - 1; index >= 0; index--) {
            Long current = order.get(index);
            Set<Long> result = new HashSet<>(direct.getOrDefault(current, Set.of()));
            Set<Long> intersection = null;
            for (KbKpEdge edge : outgoing.getOrDefault(current, List.of())) {
                Set<Long> child = memo.getOrDefault(edge.getToKpId(), Set.of());
                if ("NEST".equals(edge.getKind())) result.addAll(child);
                else if (intersection == null) intersection = new HashSet<>(child);
                else intersection.retainAll(child);
            }
            if (intersection != null) result.addAll(intersection);
            memo.put(current, result);
        }
        return memo.getOrDefault(id, new HashSet<>(direct.getOrDefault(id, Set.of())));
    }
}
