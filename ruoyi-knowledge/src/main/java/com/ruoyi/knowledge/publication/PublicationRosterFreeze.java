package com.ruoyi.knowledge.publication;

import static com.ruoyi.knowledge.publication.PublicationSupport.fail;
import static com.ruoyi.knowledge.publication.PublicationSupport.id;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONWriter;
import com.ruoyi.common.utils.SecurityUtils;
import com.ruoyi.knowledge.catalog.KbProductQuestionRef;
import com.ruoyi.knowledge.domain.KbProduct;
import com.ruoyi.knowledge.mapper.KbCatalogMapper;
import com.ruoyi.knowledge.mapper.KbProductMapper;
import com.ruoyi.knowledge.mapper.KbQuestionMapper;
import com.ruoyi.knowledge.publication.PublicationModels.*;
import com.ruoyi.knowledge.publication.PublicationRows.Publication;
import com.ruoyi.knowledge.publication.PublicationRows.PublicationCheck;
import com.ruoyi.knowledge.publication.PublicationRows.PublicationOperation;
import com.ruoyi.knowledge.review.KbReviewService;
import com.ruoyi.knowledge.service.IKbProductService;
import com.ruoyi.knowledge.storage.IKbAssetService;
import com.ruoyi.knowledge.storage.domain.KbAsset;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Service;

/** Completes a previously PDF-reviewed roster without withdrawing the existing public page. */
@Service
public class PublicationRosterFreeze {
    private static final String ACTION = "FREEZE_ROSTER";
    private static final String SHA256 = "[0-9a-f]{64}";

    public record AssetProof(@NotNull @Positive Long assetId, @NotNull @Pattern(regexp = SHA256) String sha256) {}
    public record Position(@NotNull @Positive Integer seq, @NotNull @Positive Long questionId,
            @NotNull @PositiveOrZero Long questionRowVersion, @NotNull @Pattern(regexp = SHA256) String stemHash,
            @NotNull @Pattern(regexp = SHA256) String contentHash, @NotBlank @Size(max = 500) String itemLocator,
            @NotBlank @Size(max = 1000) String answerEvidenceNote) {}
    public record ProductRoster(@NotNull @Positive Long productId, @NotNull @Positive Long versionNo,
            @NotNull @PositiveOrZero Long expectedProductRowVersion, @NotNull @Valid AssetProof pdf,
            @NotNull @Pattern(regexp = SHA256) String pdfReviewSha256,
            @NotNull @Pattern(regexp = SHA256) String rosterSha256,
            @NotEmpty @Size(max = 500) List<@NotNull @Valid Position> questions) {}
    public record Request(@NotBlank @Size(max = 100) String operationKey,
            @NotNull @PositiveOrZero Long expectedRowVersion, @NotNull @Positive Long contentVersion,
            @NotNull @Positive Long saleOperationId, @NotBlank @Size(max = 1000) String reason,
            @NotEmpty @Size(max = 20) List<@NotNull @Valid AssetProof> images,
            @NotEmpty @Size(max = 10) List<@NotNull @Valid ProductRoster> products) {}
    public record Receipt(String operationId, String publicationId, String previousSaleOperationId,
            String saleOperationId, String generationOperationId, String contentVersion,
            String checkId, int frozenPositionCount, String shareUrl) {}

    private final PublicationService service;
    private final PublicationCheckService checks;
    private final KbReviewService reviews;
    private final KbProductMapper products;
    private final KbCatalogMapper catalog;
    private final KbQuestionMapper questions;
    private final IKbProductService productService;
    private final IKbAssetService assets;

    public PublicationRosterFreeze(PublicationService service, PublicationCheckService checks,
            KbReviewService reviews, KbProductMapper products, KbCatalogMapper catalog, KbQuestionMapper questions,
            IKbProductService productService, IKbAssetService assets) {
        this.service = service;
        this.checks = checks;
        this.reviews = reviews;
        this.products = products;
        this.catalog = catalog;
        this.questions = questions;
        this.productService = productService;
        this.assets = assets;
    }

    public Receipt freeze(Long id, Request request) {
        service.support.permission("query");
        service.support.permission("edit");
        service.support.permission("check");
        service.support.permission("sale");
        if (!SecurityUtils.hasPermi("knowledge:product:edit")) {
            throw fail(403, "FORBIDDEN", "缺少成品编辑权限");
        }
        service.support.requireDistribution();
        PublicationService.key(request.operationKey());
        return service.support.gated(() -> apply(id, request));
    }

    private Receipt apply(Long publicationId, Request request) {
        Publication row = service.require(publicationId);
        service.support.own(row);
        PublicationOperation previous = service.mapper.operation(row.id, request.operationKey());
        String requestHash = service.support.hash(request);
        if (previous != null) {
            require(ACTION.equals(previous.action) && "SUCCEEDED".equals(previous.status)
                    && service.support.sameActor(previous) && requestHash.equals(previous.requestHash), "原操作键与本次请求不一致");
            return service.support.decode(previous.snapshotJson, Audit.class).receipt();
        }
        require("PUBLIC_PAGE".equals(service.support.deliveryMode()) && "ON_SALE".equals(row.status)
                && "READY".equals(row.shareState) && "text/html".equals(row.shareContentType)
                && service.shareUrl(row) != null && Objects.equals(row.contentVersion, row.sharedContentVersion)
                && Objects.equals(row.contentVersion, request.contentVersion())
                && Objects.equals(row.rowVersion, request.expectedRowVersion())
                && Objects.equals(row.lastSaleOperationId, request.saleOperationId()), "在售页面、版本或原发售已变化");
        service.noActiveSale(row.id);
        KbAsset page = assets.requireReady(row.shareAssetId);
        require("text/html".equals(page.getContentType()), "原取用页面不可用");
        PublicationOperation originalSale = service.mapper.getOperation(row.id, request.saleOperationId());
        PublicationOperation originalLink = service.mapper.operation(row.id, "generate:" + request.saleOperationId());
        require(PublicationCatalogContinuity.valid(originalSale, row, originalSale, "SALE")
                && PublicationCatalogContinuity.valid(originalLink, row, originalSale, "GENERATE_LINK"),
                "缺少该版本成功的发售及生成记录");
        Snapshot previousSale = service.support.decode(originalSale.snapshotJson, Snapshot.class);
        Input input = service.graph.read(row);
        require(previousSale != null && previousSale.publication() != null && previousSale.check() != null
                && "PASSED".equals(previousSale.check().status)
                && service.support.hash(input).equals(service.support.hash(previousSale.publication())),
                "现行发布图文、交付或题单已与原发售快照不同");
        service.graph.validate(input);
        require(request.images().stream().map(AssetProof::assetId).toList()
                .equals(input.images.stream().map(image -> image.assetId).toList()), "配图或顺序与原发售不同");
        for (AssetProof image : request.images()) verifyAsset(image, null);
        require(request.products().stream().map(ProductRoster::productId).toList()
                .equals(input.products.stream().map(item -> item.productId).toList()), "成品或顺序与原发售不同");
        List<Long> questionIds = request.products().stream().flatMap(p -> p.questions().stream())
                .map(Position::questionId).distinct().sorted().toList();
        require(questionIds.size() <= 500, "单次发售补冻至多包含500道不同题目");
        reviews.assertUsable(questionIds);
        for (int i = 0; i < request.products().size(); i++) {
            bindRoster(input.products.get(i), request.products().get(i));
        }
        // The review observer must run outside a transaction. The quality gate stays held
        // through the locked commit below, so dependent review writes cannot interleave.
        CheckResult checked = checks.evaluate(row, input, false);
        if (!"PASSED".equals(checked.status) || checked.items.stream().anyMatch(q -> Boolean.TRUE.equals(q.publicationOnly))) {
            throw new PublicationException(422, "CHECK_BLOCKED", "新增发布版本未通过常规自检", checked.issues);
        }
        var approval = reviews.freezeApprovals(questionIds);
        require(approval.size() == questionIds.size(), "存在缺失的正式批准凭据");
        OperationResult result = service.result(row);
        for (QuestionCheck q : checked.items) {
            var approved = approval.get(q.questionId);
            require(approved != null && Objects.equals(approved.rowVersion(), id(q.observedRowVersion)),
                    "正式批准与本版题目不一致：" + q.questionId);
            var reused = new QuestionResult(id(q.questionId), "REUSED", id(q.observedRowVersion),
                    approved.rowVersion(), q.contentHash, approved.operationId(), approved.policyVersion());
            require(PublicationReadGate.matches(q, approved, reused), "发布题目与批准摘要不一致：" + q.questionId);
            result.questionResults.add(reused);
        }
        return service.support.transaction(() -> {
            Publication locked = service.lock(row.id);
            require(Objects.equals(locked.rowVersion, row.rowVersion)
                    && Objects.equals(locked.lastSaleOperationId, row.lastSaleOperationId), "发布记录在自检期间已变化");
            for (ProductRoster roster : request.products()) freezeProduct(locked, request, roster);
            service.graph.validate(input);
            service.graph.freezeRosters(locked.id, input.products);
            locked.contentVersion++;
            locked.sharedContentVersion = locked.contentVersion;
            checked.contentVersion = locked.contentVersion;
            checked.dependencyHash = checks.dependency(locked.id, input, checked.items);
            saveCheck(locked, checked);
            var release = new ReleaseFacts(service.mapper.productFacts(input.products.stream().map(p -> p.productId).toList()),
                    service.mapper.publicRelationCounts(PublicationService.scope(locked.id, checked)));
            var frozen = new Snapshot(input, checked, null, service.support.deliveryMode(), release);
            return commit(locked, request, requestHash, frozen, result);
        });
    }

    private void bindRoster(ProductInput item, ProductRoster roster) {
        require("UNKNOWN".equals(item.questionListStatus) && item.questions.isEmpty()
                && Objects.equals(item.expectedQuestionCount, roster.questions().size())
                && Objects.equals(item.evidenceAssetId, roster.pdf().assetId())
                && item.note != null && item.note.contains(roster.pdfReviewSha256()), "原印件核验与待冻结题单不符：" + item.productId);
        List<QuestionInput> refs = new ArrayList<>();
        for (Position source : roster.questions()) {
            require(source.seq() == refs.size() + 1, "题序须从1连续排列：" + item.productId);
            var publication = new QuestionInput();
            publication.seq = source.seq();
            publication.questionId = source.questionId();
            publication.observedQuestionVersion = source.questionRowVersion();
            publication.observedContentHash = source.contentHash();
            publication.itemLocator = source.itemLocator();
            publication.answerAvailability = "PROVIDED";
            publication.answerEvidenceNote = source.answerEvidenceNote();
            refs.add(publication);
        }
        item.questions = refs;
        item.questionListStatus = "VERIFIED";
        item.note = "已按正式批准题目及本版 PDF 核对题单。原印件独审 SHA-256 " + roster.pdfReviewSha256() + "。";
    }

    private void freezeProduct(Publication row, Request request, ProductRoster roster) {
        Long productId = roster.productId();
        require(!service.mapper.hasOtherPublicationProduct(row.id, productId),
                "成品仍关联其他发布记录，须一并核对：" + productId);
        KbProduct locked = products.lockById(productId);
        require(locked != null && Objects.equals(locked.getRowVersion(), roster.expectedProductRowVersion())
                && locked.getVersionNo() != null && locked.getVersionNo().longValue() == roster.versionNo()
                && Objects.equals(locked.getAssetId(), roster.pdf().assetId()) && locked.getRenderJobId() == null,
                "成品版本、固定资产或归档路径不同：" + productId);
        verifyAsset(roster.pdf(), "application/pdf");
        KbProduct product = productService.get(productId);
        require("READY".equals(product.getProfile().getCatalogStatus())
                && "UNKNOWN".equals(product.getProfile().getProvenanceStatus())
                && product.getQuestionRefs() != null && product.getQuestionRefs().isEmpty(),
                "成品必须已归档且没有冻结题单：" + productId);
        var snapshot = locked.getSnapshotJson() == null ? null : JSON.parseObject(locked.getSnapshotJson());
        require(snapshot != null && "kb-product-snapshot/v2".equals(snapshot.getString("schemaVersion"))
                && snapshot.getJSONObject("profile") != null && !snapshot.containsKey("questionRosterFreeze")
                && (snapshot.getJSONArray("questionRefs") == null || snapshot.getJSONArray("questionRefs").isEmpty()),
                "成品缺少可接续的原归档快照：" + productId);
        List<KbProductQuestionRef> refs = new ArrayList<>();
        for (Position source : roster.questions()) {
            var question = questions.selectById(source.questionId());
            require(question != null && Objects.equals(question.getRowVersion(), source.questionRowVersion())
                    && source.stemHash().equals(question.getStemHash())
                    && Objects.equals(product.getProfile().getSubject(), question.getSubject()),
                    "题位对应题目版本、题干或学科已变化：" + source.questionId());
            var ref = new KbProductQuestionRef();
            ref.setSeq(source.seq());
            ref.setQuestionId(source.questionId());
            ref.setQuestionRowVersion(source.questionRowVersion());
            ref.setStemHash(source.stemHash());
            ref.setItemLocator(source.itemLocator());
            refs.add(ref);
        }
        snapshot.put("questionRefs", refs);
        snapshot.put("questionRosterFreeze", new ProductProof(id(row.id), request.operationKey(), roster.rosterSha256(),
                roster.pdfReviewSha256(), roster.pdf().sha256(), service.support.actor()));
        snapshot.getJSONObject("profile").put("provenanceStatus", "DECLARED");
        locked.setSnapshotJson(JSON.toJSONString(snapshot, JSONWriter.Feature.WriteLongAsString));
        locked.setUpdateBy(service.support.actor());
        PublicationService.changed(products.completeQuestionRoster(locked));
        PublicationService.changed(products.markQuestionRosterDeclared(productId, service.support.actor()));
        for (KbProductQuestionRef ref : refs) {
            PublicationService.changed(catalog.insertProductQuestion(productId, ref));
        }
    }

    private record ProductProof(String publicationId, String operationKey, String rosterSha256,
            String pdfReviewSha256, String pdfSha256, String actor) {}

    private void verifyAsset(AssetProof proof, String mime) {
        KbAsset stored = assets.requireReady(proof.assetId());
        require(proof.sha256().equals(stored.getSha256()) && stored.getFileSize() != null && stored.getFileSize() > 0
                && (mime == null || mime.equals(stored.getContentType())), "当前归档资产摘要或类型不同：" + proof.assetId());
    }

    private void saveCheck(Publication row, CheckResult checked) {
        var stored = service.support.stamp(new PublicationCheck());
        stored.publicationId = row.id;
        stored.contentVersion = row.contentVersion;
        stored.policyVersion = checked.policyVersion;
        stored.status = checked.status;
        stored.dependencyHash = checked.dependencyHash;
        stored.questionCount = checked.questionCount;
        stored.blockingCount = checked.blockingCount;
        stored.noticeCount = checked.noticeCount;
        stored.finishedAt = checked.finishedAt;
        service.mapper.insertPublicationCheck(stored);
        checked.checkId = stored.id;
        stored.resultsJson = service.support.encode(checked);
        PublicationService.changed(service.mapper.updatePublicationCheck(stored));
    }

    private Receipt commit(Publication row, Request request, String requestHash, Snapshot frozen, OperationResult result) {
        var audit = service.support.stamp(new PublicationOperation());
        audit.publicationId = row.id;
        audit.operationKey = request.operationKey();
        audit.action = ACTION;
        audit.requestHash = requestHash;
        audit.contentVersion = row.contentVersion;
        audit.expectedRowVersion = request.expectedRowVersion();
        audit.actorId = SecurityUtils.getUserId();
        audit.actorName = service.support.actor();
        audit.parentOperationId = request.saleOperationId();
        audit.checkId = frozen.check().checkId;
        audit.status = "SUCCEEDED";
        audit.attemptCount = 1;
        audit.finishedAt = new Date();
        audit.snapshotJson = service.support.encode(new Audit(request, null));
        service.mapper.insertPublicationOperation(audit);

        Command command = new Command();
        command.operationKey = request.operationKey() + ":sale";
        command.expectedRowVersion = row.rowVersion;
        command.contentVersion = row.contentVersion;
        command.checkId = frozen.check().checkId;
        command.reason = request.reason();
        PublicationOperation sale = service.newOperation(row, command, "SALE", frozen);
        sale.parentOperationId = request.saleOperationId();
        row.lastSaleOperationId = sale.id;
        service.support.updated(row);
        PublicationService.changed(service.mapper.updatePublication(row));
        row.rowVersion++;
        result.rowVersion = row.rowVersion;
        finish(sale, result);

        var linkCommand = new Command();
        linkCommand.operationKey = "generate:" + sale.id;
        linkCommand.expectedRowVersion = row.rowVersion;
        linkCommand.contentVersion = row.contentVersion;
        linkCommand.saleOperationId = sale.id;
        linkCommand.reason = "本次仅补冻正式题单，沿用已核对的原公开页资产和取用地址。";
        var link = service.newOperation(row, linkCommand, "GENERATE_LINK", frozen);
        link.parentOperationId = sale.id;
        finish(link, service.result(row));

        var receipt = new Receipt(id(audit.id), id(row.id), id(request.saleOperationId()), id(sale.id), id(link.id),
                id(row.contentVersion), id(frozen.check().checkId), request.products().stream().mapToInt(p -> p.questions().size()).sum(),
                service.shareUrl(row));
        audit.snapshotJson = service.support.encode(new Audit(request, receipt));
        audit.resultJson = service.support.encode(service.result(row));
        PublicationService.changed(service.mapper.updatePublicationOperation(audit));
        return receipt;
    }

    private record Audit(Request request, Receipt receipt) {}

    private void finish(PublicationOperation operation, OperationResult result) {
        operation.status = "SUCCEEDED";
        operation.finishedAt = new Date();
        operation.attemptCount = 1;
        operation.resultJson = service.support.encode(result);
        PublicationService.changed(service.mapper.updatePublicationOperation(operation));
    }

    private static void require(boolean accepted, String message) {
        if (!accepted) { throw fail(409, "ROSTER_FREEZE_CONFLICT", message); }
    }
}
