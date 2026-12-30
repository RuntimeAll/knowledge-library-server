package com.ruoyi.knowledge.growth;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.domain.KbKp;
import com.ruoyi.knowledge.dto.KbKpChapterBindingPatch;
import com.ruoyi.knowledge.dto.KbKpOutlineBinding;
import com.ruoyi.knowledge.mapper.KbReviewMapper;
import com.ruoyi.knowledge.review.KbQualityWrite;
import com.ruoyi.knowledge.search.TeachingEvidence;
import com.ruoyi.knowledge.service.IKbKpService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static com.ruoyi.knowledge.growth.GrowthDefinitionStore.*;

/** Commits one independently reviewed, subject-scoped pair. No question bodies or private IDs enter the catalog. */
@Service
public class GrowthDefinitions {
    public record Point(Long id, Long version, String name, String description) {}
    public record Method(Long id, Long version, String code, String name, String appliesWhen,
                         String reasoning, String boundaryNote) {}
    public record Request(String subject, Long outlineId, Long outlineVersion, Long nodeId,
                          Long nodeVersion, Point point, Method method) {}
    public record Result(long kpId, long kpVersion, long nodeId, long nodeVersion,
                         long outlineId, long outlineVersion, long methodId, String methodCode,
                         int definitionVersion, String methodName, boolean pointCreated, boolean methodCreated) {}

    private final GrowthDefinitionStore store;
    private final IKbKpService points;
    private final KbReviewMapper impact;
    private final TeachingEvidence teaching;

    public GrowthDefinitions(GrowthDefinitionStore store, IKbKpService points, KbReviewMapper impact,
                             TeachingEvidence teaching) {
        this.store = store;
        this.points = points;
        this.impact = impact;
        this.teaching = teaching;
    }

    /** Called only after the public maintenance operator and independent evidence have both been authenticated. */
    @KbQualityWrite
    @Transactional
    public Result resolve(Request request, String actor, String reviewer, String evidenceRef) {
        if (!"growth-independent-v1".equals(reviewer) || actor == null || actor.isBlank()
                || reviewer.equalsIgnoreCase(actor)) {
            throw new ServiceException("须由授权维护账号提交独立审核结论", 403);
        }
        validate(request, evidenceRef);
        Chapter chapter = store.chapter(request);
        ExistingPoint point = store.point(request);
        ExistingMethod method = store.method(request);
        boolean addPoint = point == null;
        boolean addMethod = method == null;
        boolean replay = !addPoint && !addMethod && point.linked()
                && store.reviewed(request, chapter, point, method, evidenceRef);
        if (!replay) {
            current(chapter.nodeVersion() == request.nodeVersion());
            if (request.point().id() != null) {
                current(point != null && point.version() == request.point().version());
            }
            if (addPoint || !point.linked()) {
                KbKp saved = addPoint ? create(request, actor, evidenceRef) : addLocation(request, point, actor);
                chapter = store.chapter(request);
                point = store.point(request);
                current(point != null && point.id() == saved.getId() && point.linked()
                        && point.version() == saved.getRowVersion() && chapter.nodeVersion() == request.nodeVersion() + 1);
                store.advancePositions(request, point, addPoint);
            }
            if (addMethod) {
                createMethod(request, actor, reviewer, evidenceRef);
                method = store.method(request);
                current(method != null);
            }
            if (!store.bound(request, chapter, point, method)) {
                store.bind(request, chapter, point, method, evidenceRef);
                current(store.reviewed(request, chapter, point, method, evidenceRef));
            }
        }
        return new Result(point.id(), point.version(), request.nodeId(), chapter.nodeVersion(),
                request.outlineId(), request.outlineVersion(), method.id(), request.method().code(),
                method.version(), request.method().name(), addPoint, addMethod);
    }

    private KbKp create(Request r, String actor, String ref) {
        var point = new KbKp();
        point.setName(r.point().name());
        point.setDescription(r.point().description());
        point.setSubject(r.subject());
        point.setCreateBy(actor);
        point.setRemark(ref);
        point.setOutlineIds(List.of(r.outlineId()));
        point.setChapterBindings(List.of(new KbKpChapterBindingPatch(r.outlineId(), List.of(r.nodeId()))));
        return points.create(point);
    }

    /** Preserve all book, chapter and hierarchy edges. A background job may never invalidate approved questions. */
    private KbKp addLocation(Request r, ExistingPoint point, String actor) {
        var existing = points.get(point.id());
        current(existing.getRowVersion() == point.version());
        var ids = new LinkedHashSet<>(impact.relatedKpIds(point.id()));
        ids.add(point.id());
        var affected = new LinkedHashSet<Long>();
        for (Long id : ids) {
            affected.addAll(impact.impacted("KP", id, 1001));
            current(affected.size() <= 1000);
        }
        if (!affected.isEmpty() && !impact.readyIds(List.copyOf(affected)).isEmpty()) {
            throw new ServiceException("补充考点教材范围会影响已批准题，需单独核对", 409);
        }
        var books = new LinkedHashSet<>(existing.getOutlineIds());
        books.add(r.outlineId());
        var nodes = new LinkedHashSet<Long>();
        for (KbKpOutlineBinding binding : existing.getOutlineBindings()) {
            if (r.outlineId().equals(binding.getOutlineId()) && binding.getNodeId() != null) {
                nodes.add(binding.getNodeId());
            }
        }
        nodes.add(r.nodeId());
        var patch = new KbKp();
        patch.setId(point.id());
        patch.setRowVersion(point.version());
        patch.setName(existing.getName());
        patch.setDescription(existing.getDescription());
        patch.setSubject(existing.getSubject());
        patch.setRemark(existing.getRemark());
        patch.setUpdateBy(actor);
        patch.setOutlineIds(List.copyOf(books));
        patch.setChapterBindings(List.of(new KbKpChapterBindingPatch(r.outlineId(), List.copyOf(nodes))));
        return points.update(patch);
    }

    private void createMethod(Request r, String actor, String reviewer, String ref) {
        Method value = r.method();
        var created = teaching.propose(Map.of("methodCode", value.code(), "subject", r.subject(),
                "name", value.name(), "appliesWhen", value.appliesWhen(), "reasoning", value.reasoning(),
                "boundaryNote", value.boundaryNote(), "expectedDefinitionVersion", 0, "evidenceRef", ref), actor);
        current(created.version() == 1 && "PENDING".equals(created.status()) && !created.reused());
        var verified = teaching.review(created.id(), Map.of("decision", "VERIFIED", "definitionVersion", 1,
                "reviewRef", ref), reviewer);
        current(verified.version() == 1 && "VERIFIED".equals(verified.status()));
    }

    private static boolean text(String s, int max) {
        return s != null && !s.isBlank() && s.equals(s.strip()) && s.length() <= max
                && s.chars().noneMatch(Character::isISOControl);
    }

    private static boolean version(Long id, Long version, long minimum) {
        return id == null ? version == null : id > 0 && version != null && version >= minimum;
    }

    private static void validate(Request r, String ref) {
        if (r == null || r.point() == null || r.method() == null || !text(r.subject(), 30)
                || r.outlineId() == null || r.nodeId() == null || !version(r.outlineId(), r.outlineVersion(), 0)
                || !version(r.nodeId(), r.nodeVersion(), 0) || ref == null || !ref.matches("growth:v1:[0-9a-f]{64}")) {
            throw new ServiceException("缺少考点、解法、教材版本或独立复核依据", 400);
        }
        Point p = r.point();
        Method m = r.method();
        if (!text(p.name(), 200) || !version(p.id(), p.version(), 0)
                || p.id() == null && !text(p.description(), 2000)
                || !text(m.name(), 160) || !version(m.id(), m.version(), 1)
                || m.code() == null || !m.code().matches("[A-Z][A-Z0-9_]{0,63}")
                || m.id() == null && (!text(m.appliesWhen(), 4096) || !text(m.reasoning(), 4096)
                || !text(m.boundaryNote(), 2048) || Objects.equals(m.appliesWhen(), m.boundaryNote()))) {
            throw new ServiceException("新增定义须具备适用条件、依据与边界，复用须固定版本", 400);
        }
    }

    static void current(boolean ok) {
        if (!ok) throw new ServiceException("考点、教材、解法定义或审核状态变化，请重新核对", 409);
    }
}
