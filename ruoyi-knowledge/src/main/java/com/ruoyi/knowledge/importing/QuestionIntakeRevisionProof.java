package com.ruoyi.knowledge.importing;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.html.KbHtmlCodec;
import com.ruoyi.knowledge.mapper.KbAutomaticReviewMapper;
import com.ruoyi.knowledge.mapper.KbAutomaticReviewMapper.SharedRevision;
import com.ruoyi.knowledge.mapper.KbAutomaticReviewMapper.UpdateReceipt;
import com.ruoyi.knowledge.storage.IKbAssetService;
import java.io.IOException;
import java.io.InputStream;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

/** Connects immutable public revisions to the exact server-retained V2 updates that produced them. */
@Component
public class QuestionIntakeRevisionProof {
    private static final int MAX_UPDATES = 20;
    private static final int MAX_RECEIPTS = 40;
    private static final String RECORD_SCHEMA = "kb-question-records/v2";
    private final KbAutomaticReviewMapper mapper;
    private final IKbAssetService assets;
    private final QuestionV2Validator validator;
    private final QuestionV2IntakeContent content;

    public QuestionIntakeRevisionProof(KbAutomaticReviewMapper mapper, IKbAssetService assets,
            QuestionV2Validator validator, KbHtmlCodec html) {
        this.mapper = mapper;
        this.assets = assets;
        this.validator = validator;
        this.content = new QuestionV2IntakeContent(assets, html);
    }

    public List<Long> verifiedUpdateItems(long questionId, String actor, LocalDate notBefore, long anchorVersion,
            boolean previouslyApproved, long rowVersion, long revisionId) {
        List<SharedRevision> revisions = mapper.sharedRevisionChain(questionId, anchorVersion, rowVersion, MAX_UPDATES + 2);
        if (revisions.size() < 2 || revisions.size() > MAX_UPDATES + 1
                || revisions.stream().anyMatch(revision -> !actor.equals(revision.createBy()))) {
            return List.of();
        }
        SharedRevision anchor = revisions.get(0);
        SharedRevision latest = revisions.get(revisions.size() - 1);
        if (anchor.observedRowVersion() > anchorVersion || !previouslyApproved && anchor.observedRowVersion() != 0
                || latest.revisionId() != revisionId || latest.observedRowVersion() != rowVersion) {
            return List.of();
        }
        List<Snapshot> snapshots = readSnapshots(questionId, revisions);
        if (snapshots.isEmpty()) { return List.of(); }
        List<String> clientKeys = snapshots.subList(1, snapshots.size()).stream()
                .map(Snapshot::clientKey).distinct().toList();
        List<UpdateReceipt> receipts = mapper.committedUpdates(questionId, actor, clientKeys, notBefore, MAX_RECEIPTS + 1);
        if (receipts.size() > MAX_RECEIPTS) { return List.of(); }
        return verifyChain(questionId, anchorVersion, previouslyApproved, snapshots, receipts);
    }

    private List<Snapshot> readSnapshots(long questionId, List<SharedRevision> revisions) {
        List<Snapshot> snapshots = new ArrayList<>();
        try {
            for (SharedRevision revision : revisions) {
                JsonNode record = QuestionV2Validator.JSON.readTree(revision.snapshotJson());
                String key = record.at("/sourceSnapshot/intakeEvidence/clientKey").asString();
                if (!RECORD_SCHEMA.equals(record.path("schemaVersion").asString()) || key.isBlank()
                        || QuestionV2Validator.id(record.path("questionId"), false, "revision.questionId") != questionId) {
                    return List.of();
                }
                snapshots.add(new Snapshot(revision, record, key));
            }
        } catch (JacksonException | ServiceException invalid) {
            return List.of();
        }
        return snapshots;
    }

    private List<Long> verifyChain(long questionId, long anchorVersion, boolean previouslyApproved,
            List<Snapshot> snapshots, List<UpdateReceipt> receipts) {
        Map<Long, Optional<QuestionV2Validator.Input>> envelopes = new HashMap<>();
        List<Long> verified = new ArrayList<>();
        for (int i = 1; i < snapshots.size(); i++) {
            Snapshot before = snapshots.get(i - 1);
            Snapshot after = snapshots.get(i);
            long previousVersion = i == 1 ? anchorVersion : before.revision().observedRowVersion();
            long expectedVersion = after.revision().observedRowVersion() - 1;
            boolean afterDependencyDemotion = i == 1 && previouslyApproved && expectedVersion == anchorVersion + 1;
            if ((expectedVersion != previousVersion && !afterDependencyDemotion)
                    || sameSnapshot(before.record(), after.record())) {
                return List.of();
            }
            Long itemId = null;
            for (UpdateReceipt receipt : receipts) {
                if (!after.clientKey().equals(receipt.clientKey())
                        || !matches(receipt, questionId, expectedVersion, before, after, envelopes)) {
                    continue;
                }
                if (itemId != null) { return List.of(); }
                itemId = receipt.itemId();
            }
            if (itemId == null) { return List.of(); }
            verified.add(itemId);
        }
        return List.copyOf(verified);
    }

    private boolean matches(UpdateReceipt receipt, long questionId, long expectedVersion, Snapshot before,
            Snapshot after, Map<Long, Optional<QuestionV2Validator.Input>> envelopes) {
        if (!batchFingerprint(receipt).equals(receipt.requestFingerprint())) { return false; }
        var saved = envelopes.computeIfAbsent(receipt.assetId(), ignored -> readEnvelope(receipt));
        if (saved.isEmpty()) { return false; }
        var input = saved.get();
        JsonNode patch = input.request().path("records").path(receipt.itemOrder());
        String key = receipt.clientKey();
        if (!receipt.idempotencyKey().equals(input.request().path("idempotencyKey").asString())
                || !"update".equals(patch.path("intent").asString()) || !key.equals(patch.path("clientKey").asString())) {
            return false;
        }
        try {
            return QuestionV2Validator.id(patch.path("questionId"), false, "update.questionId") == questionId
                    && QuestionV2Validator.id(patch.path("rowVersion"), true, "update.rowVersion") == expectedVersion
                    && sameSnapshot(after.record(), content.replayUpdate(before.revision().snapshotJson(), patch,
                            input.evidence().get(key), input.resources(),
                            QuestionV2Validator.optionalId(input.request(), "sourceId"), questionId));
        } catch (ServiceException invalid) {
            if (Integer.valueOf(503).equals(invalid.getCode())) { throw invalid; }
            return false;
        }
    }

    private static boolean sameSnapshot(JsonNode expected, JsonNode replayed) {
        if (expected.equals(replayed)) { return true; }
        // Intake archives sort JSON keys. The original writer can hash source body fields in request order.
        // Allow that one generated digest to differ only when the entire persisted source and body agree.
        return expected.isObject() && replayed.isObject() && expected.size() == replayed.size()
                && isDigest(expected.path("sourceFingerprint")) && isDigest(replayed.path("sourceFingerprint"))
                && expected.properties().stream().allMatch(entry -> "sourceFingerprint".equals(entry.getKey())
                        || entry.getValue().equals(replayed.path(entry.getKey())));
    }

    private static boolean isDigest(JsonNode value) {
        return value.isString() && value.asString().matches("[0-9a-f]{64}");
    }

    private static String batchFingerprint(UpdateReceipt receipt) {
        return QuestionIntakeService.fingerprint(QuestionV2Validator.JSON.writeValueAsBytes(
                Arrays.asList(QuestionV2Validator.SCHEMA, receipt.testRunId(), receipt.assetSha256())));
    }

    private Optional<QuestionV2Validator.Input> readEnvelope(UpdateReceipt receipt) {
        if (receipt.fileSize() < 1 || receipt.fileSize() > QuestionIntakeService.MAX_BYTES) { return Optional.empty(); }
        byte[] bytes;
        try (InputStream input = assets.openContent(receipt.assetId())) {
            bytes = input.readNBytes((int) receipt.fileSize() + 1);
        } catch (IOException | ServiceException unavailable) {
            throw new ServiceException("暂时无法读取正式修订的原始录题信封，请保留原请求重试", 503);
        }
        if (bytes.length != receipt.fileSize()
                || !QuestionIntakeService.fingerprint(bytes).equals(receipt.assetSha256())) {
            return Optional.empty();
        }
        try {
            return Optional.of(validator.validate(QuestionV2Validator.JSON.readTree(bytes)));
        } catch (JacksonException | ServiceException invalid) {
            return Optional.empty();
        }
    }

    private record Snapshot(SharedRevision revision, JsonNode record, String clientKey) {}
}
