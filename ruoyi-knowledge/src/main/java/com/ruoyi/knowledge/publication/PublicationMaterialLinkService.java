package com.ruoyi.knowledge.publication;

import static com.ruoyi.knowledge.publication.PublicationSupport.fail;
import static com.ruoyi.knowledge.publication.PublicationSupport.id;
import com.ruoyi.common.utils.SecurityUtils;
import com.ruoyi.knowledge.publication.PublicationMaterialLinks.DeferredWork;
import com.ruoyi.knowledge.publication.PublicationMaterialLinks.Frozen;
import com.ruoyi.knowledge.publication.PublicationMaterialLinks.Link;
import com.ruoyi.knowledge.publication.PublicationMaterialLinks.Page;
import com.ruoyi.knowledge.publication.PublicationMaterialLinks.Published;
import com.ruoyi.knowledge.publication.PublicationMaterialLinks.Request;
import com.ruoyi.knowledge.publication.PublicationMaterialLinks.RevokeRequest;
import com.ruoyi.knowledge.publication.PublicationMaterialLinks.Selection;
import com.ruoyi.knowledge.publication.PublicationRows.Publication;
import com.ruoyi.knowledge.publication.PublicationRows.PublicationOperation;
import com.ruoyi.knowledge.storage.domain.KbAsset;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Date;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Service;

/** Issues an opt-in link to immutable materials, without executing or changing formal sale. */
@Service
public class PublicationMaterialLinkService {
    static final String ISSUE = "MATERIAL_LINK";
    private static final String ALIAS = "MATERIAL_LINK_ALIAS";
    private static final String REVOKE = "MATERIAL_LINK_REVOKE";
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final List<DeferredWork> DEFERRED_WORK = List.of(
            new DeferredWork("QUESTION_CATALOG_REVIEW", "PENDING", "补齐成品题单并完成题目独立审核"));
    private final PublicationService service;
    private final PublicationMaterialLinkAssets material;

    public PublicationMaterialLinkService(PublicationService service, PublicationMaterialLinkAssets material) {
        this.service = service;
        this.material = material;
    }

    public Link get(Long id) {
        service.support.permission("query");
        service.support.permission("sale");
        Publication row = service.require(id);
        service.support.own(row);
        if (!eligible(row) || !service.support.distributionEnabled() || !service.support.productDownloadsEnabled()) { return inactive(row); }
        return currentLink(row, service.mapper.activeMaterialLink(id));
    }

    public Link issue(Long id, Request command) {
        service.support.permission("sale");
        PublicationService.key(command.operationKey());
        requirePublicDelivery();
        Publication row = service.require(id);
        service.support.own(row);
        var existing = service.mapper.operation(id, command.operationKey());
        if (existing != null) { return replayLink(row, command, existing); }
        requireVersions(row, command);
        var scope = Selection.read(row, service.mapper, service.support);
        var page = material.snapshot(scope);
        var current = service.mapper.activeMaterialLink(id);
        boolean verifiedPreviously = current != null
                && PublicationMaterialLinkAssets.sameMaterial(frozen(current).page(), page);
        if (!verifiedPreviously) { material.verifyOriginals(page); }
        return service.support.transaction(() -> finishIssue(id, command, page, verifiedPreviously ? current.id : null));
    }

    private Link finishIssue(Long id, Request command, Page page, Long previouslyVerifiedOperation) {
        Publication row = service.lock(id);
        service.support.own(row);
        var existing = service.mapper.operation(id, command.operationKey());
        if (existing != null) { return replayLink(row, command, existing); }
        requireVersions(row, command);
        material.requireCurrent(page, Selection.read(row, service.mapper, service.support));
        var current = service.mapper.activeMaterialLink(id);
        if (current != null && PublicationMaterialLinkAssets.sameMaterial(frozen(current).page(), page)) {
            insert(row, command, ALIAS, current.id, List.of(command.reason()));
            return link(row, current);
        }
        if (previouslyVerifiedOperation != null) { throw PublicationMaterialLinkAssets.changed(); }
        if (current != null) { service.mapper.invalidateMaterialLinks(id, service.support.actor()); }
        byte[] secret = new byte[32];
        RANDOM.nextBytes(secret);
        var snapshot = new Frozen(HexFormat.of().formatHex(secret), command.reason(), page, DEFERRED_WORK);
        return link(row, insert(row, command, ISSUE, null, snapshot));
    }

    public Link revoke(Long id, RevokeRequest command) {
        service.support.permission("sale");
        PublicationService.key(command.operationKey());
        return service.support.transaction(() -> {
            Publication row = service.lock(id);
            service.support.own(row);
            var existing = service.mapper.operation(id, command.operationKey());
            if (existing != null) {
                same(existing, command, REVOKE);
                return inactive(row);
            }
            verifyVersions(row, command.command());
            var op = service.mapper.getOperation(id, command.operationId());
            if (op == null || !ISSUE.equals(op.action)) { throw fail(404, "NOT_FOUND", "资料取用链接不存在"); }
            if ("SUCCEEDED".equals(op.status)) {
                op.status = "REVOKED";
                service.support.updated(op);
                PublicationService.changed(service.mapper.updatePublicationOperation(op));
            }
            insert(row, command, REVOKE, op.id, List.of(command.reason()));
            return inactive(row);
        });
    }

    public Published page(Long id, Long operationId, String token) {
        var active = resolve(id, operationId, token);
        requireCurrent(active);
        return new Published(active.frozen().page(), !"ON_SALE".equals(active.row().status), active.contentVersion());
    }

    public PublicationModels.PublicPublication view(Long id, Long operationId, String token) {
        return PublicationMaterialPublicView.view(page(id, operationId, token), path(id, operationId, token));
    }

    public PublicationModels.Materials materials(Long id, Long operationId, String token, String kind, String scope, Long assetId) {
        return PublicationMaterialPublicView.materials(page(id, operationId, token), path(id, operationId, token), kind, scope, assetId);
    }

    public KbAsset asset(Long id, Long operationId, String token, Long assetId) {
        var active = resolve(id, operationId, token);
        requireCurrent(active);
        return material.requireAsset(active.frozen().page(), assetId, service.support.productDownloadsEnabled());
    }

    private void requireCurrent(Active active) {
        try {
            material.requireCurrent(active.frozen().page(), Selection.read(active.row(), service.mapper, service.support));
        } catch (PublicationException e) {
            if (e.getCode() >= 500) { throw e; }
            throw PublicationMaterialLinkAssets.missing();
        }
    }

    private Active resolve(Long id, Long operationId, String token) {
        if (!service.support.distributionEnabled() || token == null || !token.matches("[0-9a-f]{64}")
                || !service.support.productDownloadsEnabled()
                || !"PUBLIC_PAGE".equals(service.support.deliveryMode())) { throw PublicationMaterialLinkAssets.missing(); }
        service.support.enabled();
        var row = service.mapper.get(id);
        var op = service.mapper.getOperation(id, operationId);
        if (!eligible(row) || !isActive(op)) { throw PublicationMaterialLinkAssets.missing(); }
        var claim = frozen(op);
        if (!MessageDigest.isEqual(token.getBytes(StandardCharsets.US_ASCII), claim.token().getBytes(StandardCharsets.US_ASCII))) {
            throw PublicationMaterialLinkAssets.missing();
        }
        return new Active(row, claim, op.contentVersion);
    }

    private Link replayLink(Publication row, Request command, PublicationOperation operation) {
        if (!List.of(ISSUE, ALIAS).contains(operation.action)) { throw conflict(); }
        same(operation, command, operation.action);
        if (ALIAS.equals(operation.action)) {
            operation = service.mapper.getOperation(row.id, operation.parentOperationId);
        }
        return currentLink(row, operation);
    }

    private Link currentLink(Publication row, PublicationOperation op) {
        if (!eligible(row) || !isActive(op) || !"PUBLIC_PAGE".equals(service.support.deliveryMode())) { return inactive(row); }
        var snapshot = frozen(op);
        try {
            material.requireCurrent(snapshot.page(), Selection.read(row, service.mapper, service.support));
        } catch (PublicationException e) {
            if (e.getCode() != 409) { throw e; }
            return inactive(row);
        }
        return link(row, op);
    }

    private Link link(Publication row, PublicationOperation op) {
        var snapshot = frozen(op);
        return new Link(service.support.publicMaterialUrl(path(row.id, op.id, snapshot.token())),
                id(row.contentVersion), id(op.id), true, "EXPEDITED", "ON_SALE",
                "ON_SALE".equals(row.status) ? List.of() : snapshot.deferredWork());
    }

    public static String path(Long id, Long operationId, String token) {
        return "/public/publications/material-links/" + id + "/" + operationId + "/" + token;
    }

    private static Link inactive(Publication row) { return new Link(null, id(row.contentVersion), null, false, null, null, List.of()); }

    private static boolean eligible(Publication row) {
        return row != null && row.deletedAt == null && List.of("PREPARING", "ON_SALE").contains(row.status);
    }

    private static boolean isActive(PublicationOperation op) {
        return op != null && ISSUE.equals(op.action) && "SUCCEEDED".equals(op.status);
    }

    private void requirePublicDelivery() {
        service.support.requireDistribution();
        if (!"PUBLIC_PAGE".equals(service.support.deliveryMode()) || !service.support.productDownloadsEnabled()) {
            throw fail(409, "STATE_CONFLICT", "当前发布台未启用网页成品取用");
        }
        service.support.publicMaterialUrl("");
    }

    private static void requireVersions(Publication row, Request command) {
        verifyVersions(row, command);
        PublicationService.preparing(row);
    }

    private static void verifyVersions(Publication row, Request command) {
        if (!Objects.equals(row.rowVersion, command.expectedRowVersion())
                || !Objects.equals(row.contentVersion, command.contentVersion())) {
            throw fail(409, "VERSION_CONFLICT", "资料版本已变化，请刷新后继续");
        }
    }

    private Frozen frozen(PublicationOperation op) {
        var claim = service.support.decode(op.snapshotJson, Frozen.class);
        if (claim == null || claim.token() == null || claim.page() == null || claim.deferredWork() == null) {
            throw fail(503, "DEPENDENCY_UNAVAILABLE", "取用回执暂不可核对");
        }
        return claim;
    }

    private PublicationOperation insert(Publication row, Record command, String action, Long parent, Object snapshot) {
        Request base = command instanceof Request req ? req : ((RevokeRequest) command).command();
        var op = service.support.stamp(new PublicationOperation());
        op.publicationId = row.id;
        op.operationKey = base.operationKey();
        op.action = action;
        op.requestHash = service.support.hash(command);
        op.contentVersion = row.contentVersion;
        op.expectedRowVersion = row.rowVersion;
        op.actorId = SecurityUtils.getUserId();
        op.actorName = service.support.actor();
        op.parentOperationId = parent;
        op.status = "SUCCEEDED";
        op.attemptCount = 1;
        op.snapshotJson = service.support.encode(snapshot);
        op.finishedAt = new Date();
        PublicationService.changed(service.mapper.insertPublicationOperation(op));
        return op;
    }

    private void same(PublicationOperation op, Record command, String action) {
        if (!service.support.sameActor(op) || !Objects.equals(op.action, action)
                || !Objects.equals(op.requestHash, service.support.hash(command))) { throw conflict(); }
    }

    private static PublicationException conflict() {
        return fail(409, "IDEMPOTENCY_CONFLICT", "原操作键与本次输入不同");
    }

    private record Active(Publication row, Frozen frozen, Long contentVersion) { }
}
