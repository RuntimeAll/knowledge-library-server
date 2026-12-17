package com.ruoyi.knowledge.review;

import com.ruoyi.knowledge.mapper.KbReviewMapper;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.SecurityUtils;
import com.ruoyi.knowledge.domain.KbKp;
import com.ruoyi.knowledge.domain.KbOccurrence;
import com.ruoyi.knowledge.domain.KbOutline;
import com.ruoyi.knowledge.domain.KbOutlineNode;
import com.ruoyi.knowledge.domain.KbQuestion;
import com.ruoyi.knowledge.domain.KbSource;
import com.ruoyi.knowledge.dto.KbQuestionQuery;
import com.ruoyi.knowledge.mapper.KbOutlineMapper;
import com.ruoyi.knowledge.mapper.KbOutlineNodeMapper;
import com.ruoyi.knowledge.service.impl.KnowledgeRules;
import java.util.List;
import java.util.Objects;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Quality serialization encloses Spring transaction advice, including importer REQUIRES_NEW. */
@Aspect
@Component
@Order(-100)
public class KbQualityWriteAspect {
    private static final int MAX_IMPACT = 1000;
    private final KbReviewGate gate;
    private final KbReviewService reviews;
    private final KbReviewMapper mapper;
    private final KbOutlineMapper outlines;
    private final KbOutlineNodeMapper nodes;
    private final TransactionTemplate transaction;

    public KbQualityWriteAspect(KbReviewGate gate, KbReviewService reviews, KbReviewMapper mapper,
            KbOutlineMapper outlines, KbOutlineNodeMapper nodes, PlatformTransactionManager manager) {
        this.gate = gate;
        this.reviews = reviews;
        this.mapper = mapper;
        this.outlines = outlines;
        this.nodes = nodes;
        transaction = new TransactionTemplate(manager);
    }

    @Around("@annotation(command)")
    public Object write(ProceedingJoinPoint invocation, KbQualityWrite command) throws Throwable {
        boolean outer = !gate.held();
        if (outer && TransactionSynchronizationManager.isActualTransactionActive())
            { throw new IllegalStateException("Quality write started inside an unguarded transaction"); }
        gate.enter();
        try {
            if (outer) { reviews.recover(); }
            if ("NONE".equals(command.dependency())) { return invocation.proceed(); }
            return transaction.execute(status -> {
                Long questionId = "QUESTION".equals(command.dependency()) && invocation.getArgs()[0] instanceof KbQuestion q ? q.getId() : null;
                Long previousVersion = questionId == null ? null : mapper.questionVersion(questionId);
                Object input = invocation.getArgs()[0];
                String method = invocation.getSignature().getName();
                var dependency = dependencyImpact(command.dependency(), method, input);
                // A new occurrence gets its identity from the insert, never the caller.
                boolean newOccurrence = "OCCURRENCE".equals(dependency.scope()) && "createOccurrence".equals(method);
                List<Long> before = List.of();
                if (!newOccurrence) {
                    before = dependency.changedPoints() == null
                            ? impact(dependency.scope(), input) : impactedPoints(dependency.changedPoints());
                }
                if (method.startsWith("delete") && !before.isEmpty()) {
                    List<Long> ready = mapper.readyIds(before);
                    if (!ready.isEmpty()) { throw new ServiceException("Deletion would invalidate reviewed questions: " + ready, 409); }
                }
                Object result;
                try { result = invocation.proceed(); }
                catch (RuntimeException | Error error) { throw error; }
                catch (Throwable error) { throw new IllegalStateException("Quality mutation failed", error); }
                if (questionId != null && java.util.Objects.equals(previousVersion, mapper.questionVersion(questionId))) { return result; }
                List<Long> after = dependency.changedPoints() == null
                        ? impact(dependency.scope(), newOccurrence ? result : input) : List.of();
                List<Long> affected = java.util.stream.Stream.concat(before.stream(), after.stream()).distinct().sorted().toList();
                if (affected.size() > MAX_IMPACT) { throw new ServiceException("依赖影响超过1000题，请提交精确治理计划", 409); }
                if (!affected.isEmpty()) { mapper.draft(affected, actor()); }
                if (result instanceof KbQualityImpact impact) { impact.setAffectedQuestionIds(affected.stream().map(String::valueOf).toList()); }
                return result;
            });
        } finally { gate.leave(); }
    }

    @Around("@annotation(command)")
    public Object read(ProceedingJoinPoint invocation, KbQualityRead command) throws Throwable {
        Object[] args = invocation.getArgs();
        if (command.allowExplicitMaintenanceLookup() && args.length == 1 && args[0] instanceof KbQuestionQuery query
                && "MAINTENANCE".equals(query.getPurpose()) && query.getIds() != null && !query.getIds().isEmpty()) {
            return invocation.proceed();
        }
        gate.enter();
        try { return invocation.proceed(); }
        finally { gate.leave(); }
    }

    private record DependencyImpact(String scope, List<Long> changedPoints) {}

    private DependencyImpact dependencyImpact(String dependency, String method, Object input) {
        if ("OUTLINE".equals(dependency) && "update".equals(method)
                && input instanceof KbOutline request && request.getId() != null
                && KbOutlineVerification.completes(outlines.selectById(request.getId()), request)) {
            return new DependencyImpact("OUTLINE_VERIFICATION", null);
        }
        if (!"OUTLINE".equals(dependency) || !"updateNode".equals(method)
                || !(input instanceof KbOutlineNode update) || update.getId() == null) {
            return new DependencyImpact(dependency, null);
        }
        KbOutlineNode previous = nodes.selectById(update.getId());
        if (!KbOutlineNodeChange.sameStructure(previous, update)
                || !Objects.equals(previous.getRowVersion(), update.getRowVersion())) {
            return new DependencyImpact(dependency, null);
        }
        List<Long> requested = update.getKpIds() == null ? null : KnowledgeRules.ids(update.getKpIds());
        var links = KbOutlineNodeChange.links(nodes.selectKpIds(update.getId()), requested);
        var changed = java.util.stream.Stream.concat(links.added().stream(), links.removed().stream()).toList();
        return new DependencyImpact(dependency, changed);
    }

    private List<Long> impact(String kind, Object input) {
        if ("OUTLINE_VERIFICATION".equals(kind)) { return List.of(); }
        if (input instanceof KbKp point && ("KP".equals(kind) || "KP_CREATE".equals(kind))) {
            java.util.Set<Long> pointIds = new java.util.TreeSet<>();
            if ("KP".equals(kind) && point.getId() != null) {
                pointIds.add(point.getId());
                pointIds.addAll(mapper.relatedKpIds(point.getId()));
            }
            if (point.getNestedIds() != null) { pointIds.addAll(point.getNestedIds()); }
            if (point.getComponentIds() != null) { pointIds.addAll(point.getComponentIds()); }
            if (point.getParentId() != null && point.getParentId() > 0) { pointIds.add(point.getParentId()); }
            return impactedPoints(pointIds);
        }
        Long id;
        if (input instanceof KbQuestion value) { id = value.getId(); }
        else if (input instanceof KbSource value) { id = value.getId(); }
        else if (input instanceof KbKp value) { id = value.getId(); }
        else if (input instanceof KbOutline value) { id = value.getId(); }
        else if (input instanceof KbOutlineNode value) { id = value.getOutlineId(); kind = "OUTLINE"; }
        else if (input instanceof KbOccurrence value) { id = value.getId(); }
        else if (input instanceof Long value) { id = value; }
        else { throw new IllegalStateException("Unsupported quality dependency argument"); }
        if ("NODE".equals(kind)) {
            KbOutlineNode node = nodes.selectById(id);
            if (node == null) { return List.of(); }
            kind = "OUTLINE";
            id = node.getOutlineId();
        }
        if (id == null) { return List.of(); }
        return impacted(kind, id);
    }

    private List<Long> impactedPoints(Iterable<Long> pointIds) {
        java.util.Set<Long> affected = new java.util.TreeSet<>();
        for (Long pointId : pointIds) {
            affected.addAll(impacted("KP", pointId));
            if (affected.size() > MAX_IMPACT) {
                throw new ServiceException("依赖影响超过1000题，请提交精确治理计划", 409);
            }
        }
        return List.copyOf(affected);
    }

    private List<Long> impacted(String kind, Long id) {
        List<Long> result = mapper.impacted(kind, id, MAX_IMPACT + 1);
        if (result.size() > MAX_IMPACT) { throw new ServiceException("依赖影响超过1000题，请提交精确治理计划", 409); }
        return result;
    }

    private static String actor() {
        try { return SecurityUtils.getUsername(); }
        catch (ServiceException exception) { return "system"; }
    }
}
