package com.ruoyi.knowledge.delivery;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONWriter;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.ruoyi.knowledge.mapper.KbProductMapper;
import com.ruoyi.knowledge.review.KbQualityWrite;
import com.ruoyi.knowledge.service.IKbProductService;
import com.ruoyi.knowledge.storage.IKbAssetService;
import java.util.LinkedHashSet;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.ruoyi.knowledge.delivery.DeliveryEvidence.current;
import static com.ruoyi.knowledge.delivery.DeliveryEvidence.id;
import static com.ruoyi.knowledge.delivery.DeliveryEvidence.positive;
import static com.ruoyi.knowledge.delivery.DeliveryEvidence.valid;

/** Append external evidence once to one exact, still unpublished draft. Never change formal references. */
@Service
public class DeliveryEvidenceAttachment {
    public record Request(Integer versionNo, String assetId, DeliveryEvidence deliveryEvidence) {
        @JsonAnySetter
        public void unknown(String name, Object value) { valid(false); }
    }

    public record Receipt(String productId, String assetId, Integer versionNo, String sha256,
                          String rosterSha256, int boundCount, int itemCount, boolean reused) {}

    private final KbProductMapper files;
    private final IKbProductService products;
    private final IKbAssetService assets;
    private final DeliveryBindings bindings;
    private final DeliveryVerifier verifier;

    public DeliveryEvidenceAttachment(KbProductMapper files, IKbProductService products, IKbAssetService assets,
                                      DeliveryBindings bindings, DeliveryVerifier verifier) {
        this.files = files;
        this.products = products;
        this.assets = assets;
        this.bindings = bindings;
        this.verifier = verifier;
    }

    @KbQualityWrite
    @Transactional
    public Receipt attach(String productId, Request request, String actor) {
        long key = id(productId);
        valid(request != null && positive(request.versionNo()) && request.deliveryEvidence() != null);
        long assetId = id(request.assetId());
        var proof = request.deliveryEvidence();
        valid(proof.ordinary());
        proof.verifyShape();

        var locked = files.lockById(key);
        current(locked != null && Objects.equals(key, locked.getId())
                && actor != null && !actor.isBlank() && actor.equals(locked.getCreateBy())
                && Objects.equals(assetId, locked.getAssetId()) && request.versionNo().equals(locked.getVersionNo())
                && locked.getMaterialId() == null && locked.getRenderJobId() == null
                && locked.getRenderOutputKey() == null);
        var product = products.get(key);
        current(Objects.equals(product.getRowVersion(), locked.getRowVersion()) && !bindings.hasPublication(key));
        verifier.verifyFile(product, proof, assets.requireOriginal(assetId));
        var snapshot = DeliveryProofs.snapshot(locked, new LinkedHashSet<>());
        current("kb-product-snapshot/v2".equals(snapshot.getString("schemaVersion"))
                && snapshot.getJSONObject("profile") != null && !snapshot.containsKey("v2Archive")
                && !snapshot.containsKey("questionRosterFreeze") && snapshot.get("materialId") == null
                && (snapshot.get("questionRefs") == null || snapshot.getJSONArray("questionRefs").isEmpty()));
        boolean reused = snapshot.containsKey("deliveryEvidence");
        if (reused) {
            // A later revision of a question cannot invalidate the original per-file receipt.
            current(proof.equals(DeliveryProofs.external(snapshot, proof.fileSha256(), new LinkedHashSet<>())));
        } else {
            verifier.verifyOrdinary(product, proof);
            snapshot.put("deliveryEvidence", proof);
            locked.setSnapshotJson(JSON.toJSONString(snapshot, JSONWriter.Feature.WriteLongAsString));
            locked.setUpdateBy(actor);
            current(files.completeQuestionRoster(locked) == 1);
        }
        int bound = (int) proof.items().stream().filter(i -> "BOUND".equals(i.bindingStatus())).count();
        return new Receipt(productId, request.assetId(), request.versionNo(), proof.fileSha256(), proof.rosterSha256(),
                bound, proof.items().size(), reused);
    }
}
