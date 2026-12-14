package com.ruoyi.knowledge.publication;

import static com.ruoyi.knowledge.publication.PublicationSupport.fail;
import com.alibaba.fastjson2.JSON;
import com.fasterxml.jackson.annotation.JsonFormat;
import com.ruoyi.common.utils.SecurityUtils;
import com.ruoyi.knowledge.mapper.KbOutlineMapper;
import com.ruoyi.knowledge.mapper.KbOutlineNodeMapper;
import com.ruoyi.knowledge.publication.PublicationModels.CheckResult;
import com.ruoyi.knowledge.publication.PublicationModels.Input;
import com.ruoyi.knowledge.publication.PublicationModels.OperationResult;
import com.ruoyi.knowledge.publication.PublicationModels.QuestionResult;
import com.ruoyi.knowledge.publication.PublicationModels.RelationLink;
import com.ruoyi.knowledge.publication.PublicationModels.Snapshot;
import com.ruoyi.knowledge.publication.PublicationRows.Publication;
import com.ruoyi.knowledge.publication.PublicationRows.PublicationOperation;
import com.ruoyi.knowledge.review.KbReviewLedger;
import com.ruoyi.knowledge.review.KbReviewService;
import com.ruoyi.knowledge.review.ReviewModels.ApprovalEvidence;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/** Derives a new live read receipt without replacing the release or approving questions. */
@Service
public class PublicationCatalogContinuity {
    static final String BASELINE = "CATALOG_BASELINE";
    static final String ACCEPTED = "CATALOG_CONTINUITY";
    private static final int MAX_QUESTIONS = 500;
    private static final Pattern ISBN = Pattern.compile("97[89](?:[- ]?\\d){10}");
    private final PublicationService service;
    private final PublicationReadGate gate;
    private final KbReviewService reviews;
    private final KbOutlineMapper outlines;
    private final KbOutlineNodeMapper chapters;

    public PublicationCatalogContinuity(PublicationService service, PublicationReadGate gate,
            KbReviewService reviews, KbOutlineMapper outlines, KbOutlineNodeMapper chapters) {
        this.service = service;
        this.gate = gate;
        this.reviews = reviews;
        this.outlines = outlines;
        this.chapters = chapters;
    }

    public record Begin(@NotBlank @Size(max = 128) String operationKey,
            @NotNull @PositiveOrZero @JsonFormat(shape = JsonFormat.Shape.STRING) Long rowVersion,
            @NotNull @Positive @JsonFormat(shape = JsonFormat.Shape.STRING) Long contentVersion,
            @NotNull @Positive @JsonFormat(shape = JsonFormat.Shape.STRING) Long fromOutlineId,
            @NotNull @Positive @JsonFormat(shape = JsonFormat.Shape.STRING) Long toOutlineId,
            @NotEmpty @Size(max = 100) Map<@NotBlank String, @NotBlank String> chapterIds,
            @NotBlank @Size(max = 1000) String evidence) { }

    public record Complete(@NotBlank @Size(max = 128) String operationKey,
            @NotNull @Positive @JsonFormat(shape = JsonFormat.Shape.STRING) Long baselineId) { }

    public record Receipt(String operationId, String publicationId, String saleOperationId,
            String contentVersion, String action) { }

    record Move(String from, String to, Map<String, String> chapters, String textbookIdentity, String chapterIdentity) { }
    record Anchor(String contentHash, String policyVersion, List<String> facts, String granularityExceptionId,
            List<com.ruoyi.knowledge.review.ReviewModels.Evidence> evidence) { }
    record Basis(String publicationInputHash, List<String> dependencies, List<RelationLink> links,
            List<String> kpSemantics, List<String> chapterBindings, String mediaHash, Map<Long, Anchor> questions) { }
    record Baseline(Move move, Basis basis, Long previousContinuity, String evidence) { }
    record Accepted(CheckResult check, OperationResult receipt, String mediaHash) { }

    public Receipt begin(Long publicationId, Begin command) {
        service.support.permission("check");
        service.support.permission("sale");
        PublicationService.key(command.operationKey());
        return service.support.gated(() -> service.support.transaction(() -> {
            Publication row = service.lock(publicationId);
            service.support.own(row);
            PublicationOperation sale = sale(row);
            var replay = replay(row, sale, command.operationKey(), BASELINE, command);
            if (replay != null) { return replay; }
            require(Objects.equals(row.rowVersion, command.rowVersion())
                    && Objects.equals(row.contentVersion, command.contentVersion()), "发售记录版本已变化");
            Move move = move(command);
            Snapshot frozen = snapshot(sale);
            Input input = service.graph.read(row);
            PublicationOperation previous = service.mapper.catalogContinuity(row.id, sale.id);
            require(gate.isCurrent(row, sale, frozen, input), "原发售的题目或依赖尚未通过校验");
            List<Long> ids = questionIds(frozen);
            var approvals = currentApprovals(ids);
            Basis before = basis(row, frozen, input, move, approvals, true);
            var stored = new Baseline(move, before, previous == null ? null : previous.id, command.evidence());
            return save(row, sale, command.operationKey(), BASELINE, command, stored);
        }));
    }

    public Receipt complete(Long publicationId, Complete command) {
        service.support.permission("check");
        service.support.permission("sale");
        PublicationService.key(command.operationKey());
        return service.support.gated(() -> service.support.transaction(() -> {
            Publication row = service.lock(publicationId);
            service.support.own(row);
            PublicationOperation sale = sale(row);
            var replay = replay(row, sale, command.operationKey(), ACCEPTED, command);
            if (replay != null) { return replay; }
            PublicationOperation original = service.mapper.getOperation(row.id, command.baselineId());
            require(valid(original, row, sale, BASELINE), "迁挂前核验记录无效");
            Baseline before = service.support.decode(original.snapshotJson, Baseline.class);
            PublicationOperation previous = service.mapper.catalogContinuity(row.id, sale.id);
            require(Objects.equals(before.previousContinuity(), previous == null ? null : previous.id),
                    "已有其他迁挂完成，请重新核验");
            var destination = outlines.selectById(Long.valueOf(before.move().to()));
            require(destination != null && "CONFIRMED".equals(destination.getStatus())
                    && before.move().textbookIdentity().equals(textbookIdentity(destination))
                    && before.move().chapterIdentity().equals(chapterIdentity(destination.getId(), before.move().chapters().values())),
                    "目标教材或章节已改变，或尚未核实");
            Snapshot frozen = snapshot(sale);
            Input input = service.graph.read(row);
            var approvals = currentApprovals(questionIds(frozen));
            Basis after = basis(row, frozen, input, before.move(), approvals, false);
            require(sameBasis(before.basis(), after), "发现教材迁挂以外的变化，请重新核对发售依据");
            Accepted accepted = recheck(row, frozen, input, approvals, after.mediaHash());
            return save(row, sale, command.operationKey(), ACCEPTED, command, accepted);
        }));
    }

    private Move move(Begin command) {
        var old = outlines.selectById(command.fromOutlineId());
        var target = outlines.selectById(command.toOutlineId());
        require(old != null && target != null && !Objects.equals(old.getId(), target.getId())
                && "TEXTBOOK".equals(old.getCatalogKind()) && "TEXTBOOK".equals(target.getCatalogKind())
                && Objects.equals(old.getSubject(), target.getSubject())
                && Objects.equals(old.getTextbookVersion(), target.getTextbookVersion())
                && Objects.equals(old.getGrade(), target.getGrade()) && Objects.equals(old.getTerm(), target.getTerm())
                && sameEdition(old.getEdition(), old.getCatalogSource(), target.getEdition(), target.getCatalogSource()),
                "只支持证据可核实的同版教材迁挂");
        require(command.chapterIds().keySet().stream().allMatch(PublicationCatalogContinuity::validId)
                && command.chapterIds().values().stream().allMatch(PublicationCatalogContinuity::validId)
                && Set.copyOf(command.chapterIds().values()).size() == command.chapterIds().size(), "章节必须逐一对应");
        chapterIdentity(old.getId(), command.chapterIds().keySet());
        return new Move(old.getId().toString(), target.getId().toString(), Map.copyOf(command.chapterIds()),
                textbookIdentity(target), chapterIdentity(target.getId(), command.chapterIds().values()));
    }

    private String chapterIdentity(Long outlineId, java.util.Collection<String> ids) {
        var requested = ids.stream().map(Long::valueOf).collect(Collectors.toSet());
        var rows = new com.ruoyi.knowledge.domain.KbOutlineNode();
        rows.setOutlineId(outlineId);
        var byId = chapters.selectList(rows).stream().collect(Collectors.toMap(n -> n.getId(), n -> n));
        var paths = new ArrayList<List<List<Object>>>();
        for (Long requestedId : requested.stream().sorted().toList()) {
            Long current = requestedId;
            var path = new ArrayList<List<Object>>();
            var visited = new java.util.HashSet<Long>();
            while (current != null) {
                var node = byId.get(current);
                require(node != null && Objects.equals(node.getOutlineId(), outlineId) && visited.add(current),
                        "迁挂章节或其父章节不在指定教材内");
                path.add(List.of(node.getId(), node.getTitle(), node.getSortOrder()));
                current = node.getParentId();
            }
            paths.add(path);
        }
        return service.support.hash(paths);
    }

    private String textbookIdentity(com.ruoyi.knowledge.domain.KbOutline outline) {
        return service.support.hash(List.of(outline.getCatalogKind(), outline.getSubject(), outline.getTextbookVersion(),
                outline.getGrade(), outline.getTerm(), editionIdentity(outline.getEdition(), outline.getCatalogSource())));
    }

    static boolean sameEdition(String oldEdition, String oldSource, String newEdition, String newSource) {
        String oldId = editionIdentity(oldEdition, oldSource);
        return !oldId.isBlank() && oldId.equals(editionIdentity(newEdition, newSource));
    }

    private static String editionIdentity(String edition, String source) {
        var isbn = ISBN.matcher(Objects.toString(edition, "") + " " + Objects.toString(source, ""));
        return isbn.find() ? isbn.group().replaceAll("\\D", "") : Objects.toString(edition, "").strip();
    }

    private static boolean validId(String id) {
        return id != null && id.matches("[1-9]\\d{0,17}");
    }

    private Basis basis(Publication row, Snapshot frozen, Input input, Move move,
            Map<Long, ApprovalEvidence> approvals, boolean before) {
        var scope = PublicationService.scope(row.id, frozen.check());
        List<RelationLink> links = service.mapper.relationLinks(scope);
        String expected = before ? move.from() : move.to();
        String retired = before ? move.to() : move.from();
        Set<String> affectedKps = links.stream().filter(link -> "KP_OUTLINE".equals(link.type())
                && expected.equals(link.toId())).map(RelationLink::fromId).collect(Collectors.toSet());
        require(!affectedKps.isEmpty() && links.stream().noneMatch(l -> "KP_OUTLINE".equals(l.type())
                && retired.equals(l.toId())), "发售关联必须完整落在迁挂前或迁挂后的对应教材");
        scope.objectType = "OUTLINE";
        scope.pageIds = List.of(Long.valueOf(expected));
        var locations = service.mapper.relationNodes(scope);
        Set<String> observed = locations.stream().map(n -> n.nodeId.toString()).collect(Collectors.toSet());
        Set<String> allowed = before ? move.chapters().keySet() : Set.copyOf(move.chapters().values());
        require(observed.equals(allowed), "章节映射须完整覆盖这份发售实际引用的章节");
        Map<Long, Anchor> questions = approvals.entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey, e -> {
            ApprovalEvidence a = e.getValue();
            return new Anchor(a.contentHash(), a.policyVersion(), a.facts().stream()
                    .map(f -> normalizeFact(f.kind(), f.identity(), f.stamp(), move, affectedKps)).sorted().toList(),
                    a.granularityExceptionId(), a.evidence() == null ? List.of() : a.evidence());
        }));
        List<String> dependencies = service.mapper.dependencyFacts(scope).stream().map(value -> {
            String[] fields = value.split(":", 3);
            return fields.length == 3 ? normalizeFact(fields[0], fields[1], fields[2], move, affectedKps) : value;
        }).sorted().toList();
        List<RelationLink> normalizedLinks = links.stream().map(l -> "KP_OUTLINE".equals(l.type())
                && move.from().equals(l.toId())
                ? new RelationLink(l.type(), l.fromType(), l.fromId(), l.toType(), move.to()) : l)
                .sorted(java.util.Comparator.comparing(RelationLink::type)
                        .thenComparing(RelationLink::fromId).thenComparing(RelationLink::toId)).toList();
        List<String> bindings = locations.stream().map(n -> n.kpId + ":"
                + move.chapters().getOrDefault(n.nodeId.toString(), n.nodeId.toString())).sorted().toList();
        return new Basis(service.support.hash(input), dependencies, normalizedLinks,
                service.mapper.catalogKpSemantics(scope), bindings, mediaHash(service, row, frozen.check()), questions);
    }

    static boolean sameBasis(Basis before, Basis after) {
        if (!before.publicationInputHash().equals(after.publicationInputHash())
                || !before.dependencies().equals(after.dependencies()) || !before.links().equals(after.links())
                || !before.kpSemantics().equals(after.kpSemantics()) || !before.chapterBindings().equals(after.chapterBindings())
                || !before.mediaHash().equals(after.mediaHash())
                || !before.questions().keySet().equals(after.questions().keySet())) { return false; }
        return before.questions().entrySet().stream().allMatch(e -> {
            Anchor old = e.getValue();
            Anchor current = after.questions().get(e.getKey());
            return old.contentHash().equals(current.contentHash()) && old.facts().equals(current.facts())
                    && Objects.equals(old.granularityExceptionId(), current.granularityExceptionId())
                    && KbReviewService.qualificationEvidence(old.evidence())
                            .equals(KbReviewService.qualificationEvidence(current.evidence()))
                    && KbReviewService.allowsCatalogApprovalPolicy(old.policyVersion(), current.policyVersion());
        });
    }

    static String mediaHash(PublicationService service, Publication row, CheckResult check) {
        return service.support.hash(service.mapper.catalogMediaFacts(PublicationService.scope(row.id, check)));
    }

    static String normalizeFact(String kind, String identity, String stamp, Move move, Set<String> affectedKps) {
        if ("OUTLINE".equals(kind) && List.of(move.from(), move.to()).contains(identity)) {
            return "OUTLINE:" + move.to();
        }
        if ("NODE".equals(kind)) {
            int separator = identity.lastIndexOf(':');
            String node = identity.substring(separator + 1);
            if (move.chapters().containsKey(node) || move.chapters().containsValue(node)) {
                return "NODE:" + identity.substring(0, separator + 1) + move.chapters().getOrDefault(node, node);
            }
        }
        if ("KP".equals(kind) && affectedKps.contains(identity)) {
            return "KP:" + identity;
        }
        return kind + ":" + identity + ":" + stamp;
    }

    private Accepted recheck(Publication row, Snapshot frozen, Input input,
            Map<Long, ApprovalEvidence> approvals, String mediaHash) {
        CheckResult check = service.support.decode(service.support.encode(frozen.check()), CheckResult.class);
        OperationResult receipt = new OperationResult();
        for (var item : check.items) {
            ApprovalEvidence approval = approvals.get(item.questionId);
            item.contentHash = KbReviewLedger.hash(JSON.toJSONBytes(List.of(approval.contentHash(), approval.facts())));
            receipt.questionResults.add(new QuestionResult(approval.questionId(), "APPROVED", approval.rowVersion(),
                    approval.rowVersion(), item.contentHash, approval.operationId(), approval.policyVersion()));
        }
        CheckResult verified = gate.evaluate(row, new Snapshot(frozen.publication(), check), input, receipt);
        require("PASSED".equals(verified.status), "当前题目审核或来源证据尚未通过");
        check.dependencyHash = verified.dependencyHash;
        return new Accepted(check, receipt, mediaHash);
    }

    private Map<Long, ApprovalEvidence> currentApprovals(List<Long> ids) {
        var unavailable = reviews.unavailableIds(ids);
        require(unavailable.isEmpty(), "当前题目须先完成独立审核");
        var approvals = reviews.freezeApprovals(ids);
        require(approvals.keySet().equals(Set.copyOf(ids)), "当前题目审核回执不完整");
        return approvals;
    }

    private static List<Long> questionIds(Snapshot frozen) {
        List<Long> ids = new ArrayList<>();
        for (var item : frozen.check().items) {
            require(!Boolean.TRUE.equals(item.publicationOnly), "仅供发售题目需要单独核验");
            ids.add(item.questionId);
        }
        require(!ids.isEmpty() && ids.size() <= MAX_QUESTIONS, "发售题目数量超出本功能范围");
        return List.copyOf(ids);
    }

    private Snapshot snapshot(PublicationOperation sale) {
        Snapshot frozen = service.support.decode(sale.snapshotJson, Snapshot.class);
        require(frozen != null && frozen.check() != null, "缺少原发售校验");
        return frozen;
    }

    private PublicationOperation sale(Publication row) {
        require("ON_SALE".equals(row.status) && row.lastSaleOperationId != null, "须有现行发售");
        var sale = service.mapper.getOperation(row.id, row.lastSaleOperationId);
        require(valid(sale, row, sale, "SALE"), "缺少当前版本的成功发售");
        return sale;
    }

    static boolean valid(PublicationOperation op, Publication row, PublicationOperation sale, String action) {
        return op != null && "SUCCEEDED".equals(op.status) && action.equals(op.action)
                && Objects.equals(row.id, op.publicationId) && Objects.equals(row.contentVersion, op.contentVersion)
                && ("SALE".equals(action) || Objects.equals(sale.id, op.parentOperationId));
    }

    private Receipt replay(Publication row, PublicationOperation sale, String key, String action, Object request) {
        var found = service.mapper.operation(row.id, key);
        if (found == null) { return null; }
        require(valid(found, row, sale, action) && service.support.sameActor(found)
                && Objects.equals(found.requestHash, service.support.hash(request)),
                "原操作键与本次输入不同");
        return receipt(found);
    }

    private Receipt save(Publication row, PublicationOperation sale, String key, String action, Object request, Object evidence) {
        var op = service.support.stamp(new PublicationOperation());
        op.publicationId = row.id;
        op.parentOperationId = sale.id;
        op.operationKey = key;
        op.action = action;
        op.requestHash = service.support.hash(request);
        op.contentVersion = row.contentVersion;
        op.expectedRowVersion = row.rowVersion;
        op.actorId = SecurityUtils.getUserId();
        op.actorName = service.support.actor();
        op.status = "SUCCEEDED";
        op.attemptCount = 0;
        op.snapshotJson = service.support.encode(evidence);
        op.finishedAt = new Date();
        service.mapper.insertPublicationOperation(op);
        return receipt(op);
    }

    private static Receipt receipt(PublicationOperation op) {
        return new Receipt(op.id.toString(), op.publicationId.toString(), op.parentOperationId.toString(),
                op.contentVersion.toString(), op.action);
    }

    private static void require(boolean valid, String message) {
        if (!valid) { throw fail(409, "CATALOG_CONTINUITY_BLOCKED", message); }
    }
}
