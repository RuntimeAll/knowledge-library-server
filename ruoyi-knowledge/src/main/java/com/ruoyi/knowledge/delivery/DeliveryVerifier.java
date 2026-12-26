package com.ruoyi.knowledge.delivery;

import com.alibaba.fastjson2.JSON;
import com.ruoyi.knowledge.composition.CompositionRules;
import com.ruoyi.knowledge.delivery.DeliveryEvidence.Item;
import com.ruoyi.knowledge.domain.KbProduct;
import com.ruoyi.knowledge.domain.KbQuestion;
import com.ruoyi.knowledge.importing.KbCurrentPartProjection;
import com.ruoyi.knowledge.layout.IKbExperienceService;
import com.ruoyi.knowledge.mapper.KbCompositionMapper;
import com.ruoyi.knowledge.mapper.KbMaterialMapper;
import com.ruoyi.knowledge.mapper.KbQuestionMapper;
import com.ruoyi.knowledge.review.KbReviewService;
import com.ruoyi.knowledge.service.IKbQuestionService;
import com.ruoyi.knowledge.storage.domain.KbAsset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Component;
import static com.ruoyi.knowledge.delivery.DeliveryEvidence.current;
import static com.ruoyi.knowledge.delivery.DeliveryEvidence.id;

/** Invoked only on first submission, under the same transaction as the immutable product. */
@Component
public class DeliveryVerifier {
    private final IKbExperienceService templates;
    private final KbMaterialMapper materials;
    private final KbCompositionMapper compositions;
    private final KbQuestionMapper locks;
    private final IKbQuestionService questions;
    private final KbCurrentPartProjection projection;
    private final KbReviewService reviews;

    public DeliveryVerifier(IKbExperienceService templates, KbMaterialMapper materials,
                            KbCompositionMapper compositions, KbQuestionMapper locks,
                            IKbQuestionService questions, KbCurrentPartProjection projection,
                            KbReviewService reviews) {
        this.templates = templates;
        this.materials = materials;
        this.compositions = compositions;
        this.locks = locks;
        this.questions = questions;
        this.projection = projection;
        this.reviews = reviews;
    }

    public void verify(KbProduct product, DeliveryEvidence evidence) {
        evidence.validate(product);
        if (evidence.ordinary()) {
            verifyOrdinary(product, evidence);
            return;
        }
        var ref = evidence.template();
        var version = templates.usableVersionForArchive(id(ref.experienceId()), id(ref.templateVersionId()));
        evidence.source().verifyVersion(version);
        String entry = version.getDefinition().getSource().getEntryResourceKey();
        current(entry != null && !entry.isBlank() && version.getAssets().stream()
                .filter(a -> entry.equals(a.getResourceKey()) && "TEMPLATE_SOURCE".equals(a.getAssetRole())).count() == 1);
        verifySlots(evidence.items());
        var byId = new HashMap<Long, KbQuestion>();
        for (long key : evidence.items().stream().map(i -> id(i.questionId())).distinct().sorted().toList()) {
            var locked = locks.lockById(key);
            current(locked != null);
            var question = questions.get(key);
            current(question != null && Objects.equals(key, question.getId())
                    && Objects.equals(locked.getRowVersion(), question.getRowVersion())
                    && Objects.equals(locked.getContentRevisionId(), question.getContentRevisionId())
                    && Objects.equals(question.getSubject(), product.getProfile().getSubject()));
            byId.put(key, question);
        }
        for (Item item : evidence.items()) { verifyQuestion(byId.get(id(item.questionId())), item); }
    }

    /** Validate distinct questions under the quality write barrier without loading chapters or occurrences. */
    void verifyOrdinary(KbProduct product, DeliveryEvidence evidence) {
        var ids = evidence.items().stream().filter(i -> "BOUND".equals(i.bindingStatus()))
                .map(i -> id(i.questionId())).distinct().sorted().toList();
        if (ids.isEmpty()) { return; }
        var rows = locks.lockDeliveryQuestions(ids);
        current(rows.size() == ids.size());
        var byId = new HashMap<Long, KbQuestion>();
        for (var row : rows) {
            current(Objects.equals(row.getSubject(), product.getProfile().getSubject()));
            row.setKpIds(new ArrayList<>());
            row.setAssetIds(new ArrayList<>());
            byId.put(row.getId(), row);
        }
        for (var kp : locks.selectKpsForQuestions(ids)) {
            byId.get(kp.getQuestionId()).getKpIds().add(kp.getKpId());
        }
        for (var asset : locks.selectAssetsForQuestions(ids)) {
            byId.get(asset.questionId()).getAssetIds().add(asset.assetId());
        }
        // The readiness digest includes dependencies. Never substitute the stored content-revision hash.
        for (var row : rows) { row.setContentHash(reviews.contentHash(row)); }
        for (var item : evidence.items()) {
            if ("BOUND".equals(item.bindingStatus())) {
                var row = byId.get(id(item.questionId()));
                current(row != null);
                verifyQuestion(row, item);
            }
        }
    }

    public void verifyFile(KbProduct product, DeliveryEvidence evidence, KbAsset asset) {
        current(asset != null && product.getAssetId().equals(asset.getAssetId())
                && "READY".equals(asset.getStatus()) && "application/pdf".equals(asset.getContentType())
                && evidence.fileSha256().equals(asset.getSha256())
                && product.getProfile() != null && evidence.roleAllowed(product.getProfile().getAudienceRole())
                && evidence.acceptsResource(product.getProfile().getResourceType())
                && "DRAFT".equals(product.getProfile().getCatalogStatus())
                && "UNKNOWN".equals(product.getProfile().getProvenanceStatus())
                && product.getQuestionRefs() != null && product.getQuestionRefs().isEmpty());
    }

    private record Paper(long materialId, int version) {}

    private void verifySlots(List<Item> items) {
        var slots = new HashMap<Paper, List<CompositionRules.Slot>>();
        for (long material : items.stream().map(i -> id(i.sourceSlot().materialId())).distinct().sorted().toList()) {
            current(materials.lockById(material) != null);
        }
        for (var item : items) {
            var origin = item.sourceSlot();
            var paper = new Paper(id(origin.materialId()), origin.structureVersion());
            var ordered = slots.computeIfAbsent(paper, key -> {
                var raw = compositions.version(key.materialId(), key.version());
                current(raw != null);
                return CompositionRules.orderedSlots(CompositionRules.validate(JSON.parseObject(raw), false));
            });
            current(item.sourcePosition() <= ordered.size());
            var selected = ordered.get(item.sourcePosition() - 1);
            current(origin.slotId().equals(selected.key()) && id(item.questionId()) == selected.questionId());
        }
    }

    private void verifyQuestion(KbQuestion question, Item item) {
        current(item.questionRowVersion().equals(Objects.toString(question.getRowVersion(), null))
                && Objects.equals(item.contentRevisionId(), Objects.toString(question.getContentRevisionId(), null))
                && item.contentHash().equals(question.getContentHash()));
        if (item.partKey() == null || item.partKey().isEmpty()) { return; }
        var body = projection.read(question, item.partKey());
        current(body.missing() == null);
        int index = -1;
        for (String required : item.requiresPartKeys()) {
            int at = body.partKeys().indexOf(required);
            current(at > index && projection.read(question, required).missing() == null);
            index = at;
        }
        current(body.partKeys().indexOf(item.partKey()) > index);
    }
}
