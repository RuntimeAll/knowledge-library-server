package com.ruoyi.knowledge.composition;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.alibaba.fastjson2.JSONWriter;
import java.nio.charset.StandardCharsets;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.domain.KbMaterial;
import com.ruoyi.knowledge.layout.KbLayoutProtocol;
import com.ruoyi.knowledge.mapper.KbAgentSubmissionMapper;
import com.ruoyi.knowledge.mapper.KbCompositionMapper;
import com.ruoyi.knowledge.mapper.KbMaterialMapper;
import com.ruoyi.knowledge.mapper.KbQuestionMapper;
import com.ruoyi.knowledge.review.KbReviewService;
import com.ruoyi.knowledge.review.KbQualityWrite;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import static com.ruoyi.knowledge.composition.CompositionRules.*;
import static com.ruoyi.knowledge.service.impl.KnowledgeRules.changed;
import static com.ruoyi.knowledge.service.impl.KnowledgeRules.found;

@Service
public class KbCompositionService {
    private static final String OPERATION = "COMPOSITION_V2";
    private static final String REQUEST = "INVALID_COMPOSITION_REQUEST";
    private static final Set<String> BODY_FIELDS = Set.of(
            "title", "type", "scoringMode", "nodes", "slots", "requirements");
    private static final Set<String> FIELDS = Set.of("schemaVersion", "idempotencyKey", "operation",
            "compositionId", "expectedStructureVersion", "title", "type", "scoringMode",
            "nodes", "slots", "requirements");

    private final KbCompositionMapper compositions;
    private final KbMaterialMapper materials;
    private final KbQuestionMapper questions;
    private final KbAgentSubmissionMapper receipts;
    private final KbReviewService reviews;

    public KbCompositionService(KbCompositionMapper compositions, KbMaterialMapper materials,
            KbQuestionMapper questions, KbAgentSubmissionMapper receipts, KbReviewService reviews) {
        this.compositions = compositions;
        this.materials = materials;
        this.questions = questions;
        this.receipts = receipts;
        this.reviews = reviews;
    }

    public JSONObject version(long id, int version) {
        return JSON.parseObject(found(compositions.version(id, version)));
    }

    @KbQualityWrite(dependency = "NONE")
    @Transactional
    public JSONObject submit(Map<String, Object> request, String actor) {
        fields(request, FIELDS, REQUEST);
        demand(SCHEMA.equals(request.get("schemaVersion")), REQUEST, "协议版本无效");
        String key = text(request, "idempotencyKey", 128, REQUEST);
        String operation = text(request, "operation", 16, REQUEST);
        demand(Set.of("CREATE", "UPDATE", "FINALIZE").contains(operation), REQUEST, "操作无效");
        String hash = KbLayoutProtocol.hash(JSON.toJSONString(request, JSONWriter.Feature.MapSortField)
                .getBytes(StandardCharsets.UTF_8));
        receipts.claim(actor, OPERATION, key, hash);
        var receipt = found(receipts.lock(actor, OPERATION, key));
        if (!hash.equals(receipt.getRequestHash()))
            throw new ServiceException("IDEMPOTENCY_CONFLICT｜同键已经绑定另一请求", 409);
        if (receipt.getResourceId() != null) {
            JSONObject replay = JSON.parseObject(found(compositions.byReceipt(receipt.getResourceId())));
            if (!"FINALIZE".equals(operation)) replay.put("status", "DRAFT");
            return replay;
        }

        var version = save(request, actor, operation);
        changed(receipts.complete(actor, OPERATION, key, version.id));
        return JSON.parseObject(version.structureJson);
    }

    @KbQualityWrite(dependency = "NONE")
    @Transactional
    public void deleteDraft(long id, int expectedStructureVersion) {
        demand(id > 0 && expectedStructureVersion > 0, REQUEST, "卷编号或结构版本无效");
        found(materials.lockById(id));
        Integer current = compositions.currentVersion(id);
        if (current == null || current != expectedStructureVersion)
            throw new ServiceException("COMPOSITION_VERSION_CONFLICT｜当前结构版本已变化", 409);
        if (compositions.hasProtectedVersion(id) || materials.countProducts(id) > 0 || compositions.hasRenderJob(id))
            throw new ServiceException("COMPOSITION_REFERENCED｜已有定稿版本、生成任务或成品，不能删除", 409);
        materials.deleteItems(id);
        materials.deleteReferences(id);
        // Preserve the existing request receipts so that replay cannot recreate a deleted draft.
        if (compositions.deleteDraftVersions(id) == 0)
            throw new ServiceException("COMPOSITION_VERSION_CONFLICT｜草稿版本已变化", 409);
        changed(materials.deleteById(id));
    }

    private KbCompositionMapper.Version save(Map<String, Object> request, String actor, String operation) {
        boolean create = "CREATE".equals(operation);
        boolean finalize = "FINALIZE".equals(operation);
        Map<String, Object> body = body(request);
        Long materialId = null;
        int next = 1;
        if (create) {
            demand(!request.containsKey("compositionId") && !request.containsKey("expectedStructureVersion"),
                    REQUEST, "创建由系统分配组合与结构版本");
        } else {
            materialId = id(request, "compositionId");
            int expected = positiveInt(request, "expectedStructureVersion", REQUEST);
            found(materials.lockById(materialId));
            Integer current = compositions.currentVersion(materialId);
            if (current == null || current != expected || (!finalize && current == Integer.MAX_VALUE))
                throw new ServiceException("COMPOSITION_VERSION_CONFLICT｜当前结构版本已变化", 409);
            next = finalize ? current : current + 1;
            if (finalize) {
                demand(body.isEmpty(), REQUEST, "定稿仅确认已提交的结构版本");
                JSONObject old = version(materialId, current);
                if (!"DRAFT".equals(old.getString("status")))
                    throw new ServiceException("COMPOSITION_VERSION_CONFLICT｜只能定稿当前草稿", 409);
                body = body(old);
            }
        }

        Structure structure = validate(body, finalize);
        verifyReferences(structure, finalize);
        if (create) materialId = createMaterial(actor, structure.title());
        body.put("schemaVersion", SCHEMA);
        body.put("compositionId", Long.toString(materialId));
        body.put("structureVersion", next);
        body.put("status", finalize ? "FINALIZED" : "DRAFT");
        String content = KbLayoutProtocol.json(body);
        var saved = new KbCompositionMapper.Version(materialId, next, content);
        if (finalize) {
            changed(compositions.finalizeDraft(saved));
            saved.id = found(compositions.receiptId(materialId, next));
        } else {
            changed(compositions.insert(saved));
            refreshLegacyIndex(materialId, structure);
        }
        changed(compositions.setCurrent(materialId, next, content, structure.title(), actor));
        return saved;
    }

    private static Map<String, Object> body(Map<String, Object> request) {
        Map<String, Object> body = new LinkedHashMap<>();
        for (String field : BODY_FIELDS) {
            if (request.containsKey(field)) body.put(field, request.get(field));
        }
        return body;
    }

    private long createMaterial(String actor, String title) {
        KbMaterial material = new KbMaterial();
        material.setCreateBy(actor);
        material.setTitle(title);
        material.setSelectionMode("MIXED");
        changed(materials.insert(material));
        return material.getId();
    }

    private void verifyReferences(Structure structure, boolean finalize) {
        final String code = "INVALID_COMPOSITION_REFERENCE";
        for (Node node : structure.nodes()) {
            if (node.outline() != null)
                demand(compositions.hasOutlineNode(node.outline()), code, node.key() + " 大纲节点不存在");
            if (node.point() != null)
                demand(compositions.hasPoint(node.point()), code, node.key() + " 考点不存在");
        }
        var questionIds = structure.slots().stream().map(Slot::questionId).distinct().sorted().toList();
        for (long questionId : questionIds)
            demand(questions.lockById(questionId) != null, code, "题目不存在 " + questionId);
        if (finalize) reviews.assertTeacherUsable(questionIds);
        Map<Long, Set<String>> keys = new HashMap<>();
        for (Slot slot : structure.slots()) {
            if (!slot.partScores().isEmpty()) {
                validatePartScores(slot, keys.computeIfAbsent(slot.questionId(), this::questionItemKeys));
            }
        }
    }

    private Set<String> questionItemKeys(long questionId) {
        String raw = compositions.questionRecord(questionId);
        if (raw == null) return Set.of();
        var items = JSON.parseObject(raw).getJSONArray("items");
        if (items == null) return Set.of();
        Set<String> keys = new HashSet<>();
        for (int i = 0; i < items.size(); i++) keys.add(items.getJSONObject(i).getString("key"));
        return keys;
    }

    private void refreshLegacyIndex(long materialId, Structure structure) {
        var ids = new LinkedHashSet<Long>();
        orderedSlots(structure).forEach(slot -> ids.add(slot.questionId()));
        materials.deleteItems(materialId);
        int sequence = 1;
        for (long id : ids) changed(materials.insertItem(materialId, id, sequence++));
    }
}
