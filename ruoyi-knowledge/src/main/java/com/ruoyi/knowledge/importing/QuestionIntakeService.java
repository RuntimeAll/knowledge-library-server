package com.ruoyi.knowledge.importing;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.SecurityUtils;
import com.ruoyi.knowledge.catalog.KbExamSourcePreflight;
import com.ruoyi.knowledge.service.IKbSourceService;
import com.ruoyi.knowledge.importing.domain.KbImportBatch;
import com.ruoyi.knowledge.importing.domain.KbImportItem;
import com.ruoyi.knowledge.importing.mapper.KbImportMapper;
import com.ruoyi.knowledge.storage.IKbAssetService;
import com.ruoyi.knowledge.storage.KbAssetServiceImpl;
import com.ruoyi.knowledge.storage.domain.KbAsset;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectWriter;
import tools.jackson.databind.SerializationFeature;

@Service
@Profile({"task-center-local", "knowledge-v2"})
public class QuestionIntakeService {
    public static final int MAX_BYTES = 4 * 1024 * 1024;
    public static final String ASSET_PURPOSE = "IMPORT_INTAKE";
    private static final Set<String> TERMINAL = Set.of("SUCCESS", "PARTIAL", "FAILED");
    private static final ObjectWriter CANONICAL = QuestionV2Validator.JSON.writer().with(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
    private final QuestionIntakeValidator v1;
    private final QuestionV2Validator v2;
    private final IKbRecordImportService records;
    private final IKbImportService imports;
    private final IKbAssetService assets;
    private final KbImportMapper batches;
    private final KbImportLeaseManager leases;
    private final KbImportItemWorker worker;
    private final QuestionV2Writer writer;

    private final IKbSourceService sources;

    public record Receipt(String schemaVersion, KbImportBatch batch, List<JsonNode> intake,
                          KbExamSourcePreflight sourcePreflight) {}

    public QuestionIntakeService(QuestionIntakeValidator v1, QuestionV2Validator v2, IKbRecordImportService records,
                                 IKbImportService imports, IKbAssetService assets, KbImportMapper batches,
                                 KbImportLeaseManager leases, KbImportItemWorker worker, QuestionV2Writer writer,
                                 IKbSourceService sources) {
        this.v1 = v1;
        this.v2 = v2;
        this.records = records;
        this.imports = imports;
        this.assets = assets;
        this.batches = batches;
        this.leases = leases;
        this.worker = worker;
        this.writer = writer;
        this.sources = sources;
    }

    public Receipt submit(byte[] bytes, String testRunId) {
        if (bytes.length == 0 || bytes.length > MAX_BYTES) throw new ServiceException("录题信封须在 4MiB 以内", 400);
        JsonNode root;
        byte[] content;
        try {
            root = QuestionV2Validator.JSON.readTree(bytes);
            if (root == null || !root.isObject()) throw new ServiceException("录题信封须为 JSON 对象", 400);
            content = CANONICAL.writeValueAsBytes(QuestionV2Validator.JSON.readValue(bytes, Map.class));
        } catch (JacksonException invalid) {
            throw new ServiceException("录题 JSON 格式不正确或字段重复", 400);
        }
        String runId = assets.validateTestRunId(testRunId);
        String version = root.path("schemaVersion").asString();
        if (QuestionV2Validator.SCHEMA.equals(version)) {
            var input = v2.validate(root);
            var records = input.request().path("records");
            if (records.valueStream().anyMatch(record ->
                    QuestionRelationshipRevision.INTENT.equals(record.path("intent").asString()))
                    && !SecurityUtils.isAdmin()) {
                throw new ServiceException("公共草稿关系修订需要系统管理员权限", 403);
            }
            if (records.valueStream().anyMatch(record -> Set.of("update", QuestionRelationshipRevision.INTENT)
                    .contains(record.path("intent").asString()))
                    && !SecurityUtils.hasPermi("knowledge:question:edit")) {
                throw new ServiceException("修订公共题需要题目修改权限", 403);
            }
            String key = input.request().path("idempotencyKey").asString();
            Long sourceId = QuestionV2Validator.optionalId(input.request(), "sourceId");
            KbExamSourcePreflight check = sourceId == null ? null : sourcePreflight(sourceId);
            return new Receipt(version, submitV2(input, key, content, runId), intakeEntries(root.path("intake")), check);
        }
        var envelope = v1.parse(bytes);
        v1.validate(envelope);
        String key = envelope.request().idempotencyKey();
        reserve(key, content, runId);
        return new Receipt(version, records.importRecords(envelope.request(), runId), intakeEntries(root.path("intake")), null);
    }

    public Receipt get(Long batchId) {
        KbImportBatch batch = imports.get(batchId);
        KbAsset asset = assets.findOwnUpload(evidenceKey(batch.getIdempotencyKey()));
        if (asset == null || !ASSET_PURPOSE.equals(asset.getPurpose())
                || !Objects.equals(batch.getTestRunId(), asset.getTestRunId())) {
            throw new ServiceException("该批次没有统一录题回执", 404);
        }
        byte[] content = read(asset);
        try {
            JsonNode saved = QuestionV2Validator.JSON.readTree(content);
            return receipt(saved.path("schemaVersion").asString(), batch, saved.path("intake"));
        } catch (JacksonException invalid) {
            throw new ServiceException("录题回执内容无法解析", 500);
        }
    }

    public KbExamSourcePreflight sourcePreflight(Long sourceId) {
        return sources.examPreflight(sourceId);
    }

    private Receipt receipt(String version, KbImportBatch batch, JsonNode intake) {
        KbExamSourcePreflight check = QuestionV2Validator.SCHEMA.equals(version) && batch.getSourceId() != null
                ? sourcePreflight(batch.getSourceId()) : null;
        return new Receipt(version, batch, intakeEntries(intake), check);
    }

    private static List<JsonNode> intakeEntries(JsonNode value) {
        return value.isArray() ? value.valueStream().toList() : null;
    }

    private KbImportBatch submitV2(QuestionV2Validator.Input input, String key, byte[] content, String runId) {
        var request = input.request();
        Long sourceId = QuestionV2Validator.optionalId(request, "sourceId");
        writer.validateBatch(input, sourceId, batches.selectInstanceId());
        KbAsset asset = reserve(key, content, runId);
        String actor = SecurityUtils.getUsername();
        String hash = fingerprint(CANONICAL.writeValueAsBytes(Arrays.asList(QuestionV2Validator.SCHEMA, runId, asset.getSha256())));
        KbImportBatch batch = batches.selectByKey(actor, key);
        if (batch == null) {
            batch = new KbImportBatch();
            batch.setIdempotencyKey(key);
            batch.setRequestFingerprint(hash);
            batch.setStatus("RECEIVING");
            batch.setTotalCount(request.path("records").size());
            batch.setSuccessCount(0);
            batch.setFailureCount(0);
            batch.setInputAssetId(asset.getAssetId());
            batch.setInputReady(true);
            batch.setSourceId(sourceId);
            batch.setTestRunId(runId);
            batch.setCreateBy(actor);
            try {
                batches.insertBatch(batch);
            } catch (DuplicateKeyException conflict) {
                batch = batches.selectByKey(actor, key);
            }
        }
        if (batch == null || !actor.equals(batch.getCreateBy()) || !key.equals(batch.getIdempotencyKey())
                || !hash.equals(batch.getRequestFingerprint()) || !asset.getAssetId().equals(batch.getInputAssetId())) {
            throw new ServiceException("该幂等键已用于其他录入内容", 409);
        }
        if (TERMINAL.contains(batch.getStatus())) return imports.get(batch.getBatchId());
        KbImportLeaseManager.Lease lease;
        try {
            lease = leases.acquire(batch);
        } catch (ServiceException busy) {
            return imports.get(batch.getBatchId());
        }
        try (lease) {
            batch.setStatus("PROCESSING");
            advance(batch);
            int index = 0;
            for (JsonNode record : request.path("records")) {
                if (batches.selectItem(batch.getBatchId(), index) == null) {
                    lease.check();
                    String clientKey = record.path("clientKey").asString();
                    try {
                        writer.write(batch, index, record, input.evidence().get(clientKey), input.resources());
                    } catch (ServiceException invalid) {
                        lease.check();
                        KbImportItem item = QuestionV2Writer.item(batch, index, record, "FAILED", null,
                                invalid.getMessage());
                        worker.recordFailure(batch, item);
                    }
                }
                index++;
            }
            var items = batches.selectItems(batch.getBatchId());
            if (items.size() != batch.getTotalCount()) throw new ServiceException("录题回执未齐，请使用相同信封恢复", 409);
            int failed = (int) items.stream().filter(item -> "FAILED".equals(item.getStatus())).count();
            batch.setSuccessCount(items.size() - failed);
            batch.setFailureCount(failed);
            batch.setStatus(failed == 0 ? "SUCCESS" : failed == items.size() ? "FAILED" : "PARTIAL");
            advance(batch);
        }
        return imports.get(batch.getBatchId());
    }

    private KbAsset reserve(String key, byte[] content, String runId) {
        String actor = SecurityUtils.getUsername();
        String fileKey = evidenceKey(key);
        KbAsset evidence = assets.findOwnUpload(fileKey);
        KbImportBatch previous = batches.selectByKey(actor, key);
        if (previous != null && (evidence == null || !actor.equals(previous.getCreateBy())
                || !key.equals(previous.getIdempotencyKey()) || !Objects.equals(previous.getTestRunId(), runId))) {
            throw new ServiceException("该幂等键已用于其他导入批次", 409);
        }
        if (evidence != null && (!ASSET_PURPOSE.equals(evidence.getPurpose())
                || !Objects.equals(evidence.getTestRunId(), runId) || !fingerprint(content).equals(evidence.getSha256()))) {
            throw new ServiceException("该幂等键已用于不同录题信封或测试批次", 409);
        }
        return assets.uploadBytes(content, "question-intake.json", "application/json", ASSET_PURPOSE, runId, fileKey);
    }

    private byte[] read(KbAsset asset) {
        if (asset.getFileSize() == null || asset.getFileSize() > MAX_BYTES)
            throw new ServiceException("录题回执文件大小不合法", 500);
        try (InputStream stream = assets.openContent(asset.getAssetId())) {
            byte[] bytes = stream.readNBytes(MAX_BYTES + 1);
            if (bytes.length != asset.getFileSize() || !fingerprint(bytes).equals(asset.getSha256()))
                throw new ServiceException("录题回执与原始摘要不匹配", 409);
            return bytes;
        } catch (IOException invalid) {
            throw new ServiceException("无法读取录题回执", 503);
        }
    }

    private void advance(KbImportBatch batch) {
        if (batches.updateBatch(batch) != 1) throw new ServiceException("录题租约已失效，请使用原信封恢复", 409);
    }

    private static String evidenceKey(String key) {
        return "kb-intake:" + fingerprint(key.getBytes(StandardCharsets.UTF_8));
    }

    static String fingerprint(byte[] bytes) {
        return KbAssetServiceImpl.sha256(bytes);
    }
}
