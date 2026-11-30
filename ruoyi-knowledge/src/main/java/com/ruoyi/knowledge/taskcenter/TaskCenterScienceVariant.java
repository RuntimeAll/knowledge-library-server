package com.ruoyi.knowledge.taskcenter;

import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.knowledge.storage.TaskPrivateAssetPurpose;
import com.ruoyi.knowledge.taskcenter.mapper.TaskCenterMapper;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.check;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.number;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.object;

/** A reference-image variant remains a private task result, never an approved question-bank import. */
final class TaskCenterScienceVariant {
    static final String MAPPING = "prd103-science-image-variant";
    private static final String ARCHIVE_SCHEMA = "owner-science-variant-archive/v1";
    private static final long MAX_IMAGE_BYTES = 8L * 1024 * 1024;
    private static final int MAX_UNITS = 24;
    private static final Set<String> IMAGE_TYPES = Set.of("image/jpeg", "image/png");

    private TaskCenterScienceVariant() { }

    static boolean enabled(TaskCenterRows.Work work, JSONObject spec) {
        if (!"VARIANT".equals(work.taskType) || spec == null) { return false; }
        var capability = spec.getJSONObject("productionCapabilityRef");
        var parameters = spec.getJSONObject("parameters");
        return capability != null && MAPPING.equals(capability.getString("mappingId"))
                && parameters != null && "SCIENCE".equals(parameters.getString("subject"));
    }

    static void verifyPublish(TaskCenterModels.Spec spec, String owner, TaskCenterMapper mapper) {
        check("VARIANT".equals(spec.taskType()) && "SCIENCE".equals(spec.parameters().getString("subject"))
                        && spec.raw().get(TaskCenterVariantSelection.KEY) == null
                        && spec.raw().get("referenceProduct") == null,
                "科学举一反三使用本人上传的参考图片，无需选择题库母题", 400);
        int original = spec.parameters().getIntValue("originalCount");
        int derived = spec.parameters().getIntValue("variantCount") + spec.parameters().getIntValue("extensionCount");
        check((original == 0 || original == 1) && derived >= 1 && original + derived <= MAX_UNITS,
                "科学参考图每组可保留 0 或 1 道原题，至少 1 道变式或拓展，每批合计最多 24 道", 400);
        var refs = spec.attachments();
        check(refs != null && !refs.isEmpty() && refs.size() <= 4, "请上传 1 至 4 张清晰的 PNG 或 JPEG 参考图片", 400);
        var inputs = mapper.assets(refs.stream().map(ref -> number(ref.assetId())).toList());
        check(inputs.size() == refs.size() && inputs.stream().allMatch(asset -> input(asset, owner)),
                "参考图须为本人已上传且就绪的 PNG 或 JPEG 任务原件", 403);
        check(inputs.stream().allMatch(asset -> asset.fileSize <= MAX_IMAGE_BYTES),
                "科学举一反三每张参考图不能超过 8 MiB，请压缩图片后重新上传", 400);
        var outputs = spec.deliverables();
        check(outputs.size() == 2 && matches(outputs.get(0), "student", "STUDENT", null)
                        && matches(outputs.get(1), "answer", "ANSWER", "student"),
                "科学举一反三当前交付学生 PDF 与配套独立答案 PDF", 400);
    }

    private static boolean matches(TaskCenterModels.Deliverable output, String key, String role, String answerFor) {
        return key.equals(output.key()) && role.equals(output.role()) && "PDF".equals(output.format())
                && Objects.equals(answerFor, output.answerFor());
    }

    static JSONObject resolvedSpec(TaskCenterRows.Execution execution) {
        var resolved = object(execution.resolvedInputSnapshotJson);
        var envelope = resolved == null ? null : resolved.getJSONObject("inputEnvelope");
        return envelope == null ? null : envelope.getJSONObject("spec");
    }

    static void verifyResult(TaskCenterRows.Work work, TaskCenterRows.Execution execution, TaskCenterModels.Manifest manifest,
            List<TaskCenterModels.ManifestFile> files, TaskCenterMapper mapper) {
        check(files.size() == 2 && files.stream().allMatch(file -> "application/pdf".equals(file.contentType())
                        && file.size() > 0 && file.pageCount() != null && file.pageCount() > 0)
                        && "STUDENT".equals(files.get(0).role()) && files.get(0).answerForFileId() == null
                        && "ANSWER".equals(files.get(1).role()) && files.get(0).fileId().equals(files.get(1).answerForFileId())
                        && !Objects.equals(files.get(0).assetId(), files.get(1).assetId())
                        && "PASSED".equals(manifest.selfCheck().status()),
                "科学举一反三须回传已复核的学生卷与独立答案 PDF", 422);
        var receipt = manifest.knowledgeReceipt().structuredContent();
        check(receipt != null && ARCHIVE_SCHEMA.equals(receipt.getString("schemaVersion"))
                        && "OWNER_TASK".equals(receipt.getString("scope")) && "SCIENCE".equals(receipt.getString("subject"))
                        && Boolean.FALSE.equals(receipt.get("sharedCatalog")),
                "科学参考图结果须使用本人任务范围的归档回执", 422);
        var review = receipt.getJSONObject("independentReview");
        check(review != null && sha(review.getString("candidateSha256")) && sha(review.getString("evidenceSha256"))
                        && "SEPARATE_MODEL_CONTEXT".equals(review.getString("method")),
                "缺少独立复核依据", 422);
        var staged = receipt.getJSONArray("stagedAssets");
        check(staged != null && staged.size() == files.size(), "私有产物回执与结果清单不符", 422);
        for (int i = 0; i < files.size(); i++) {
            var actual = files.get(i);
            var saved = staged.getJSONObject(i);
            check(saved != null && actual.fileId().equals(saved.getString("fileId"))
                            && actual.assetId().equals(saved.getString("assetId"))
                            && actual.role().equals(saved.getString("role"))
                            && actual.contentType().equals(saved.getString("contentType"))
                            && Objects.equals(actual.sha256(), saved.getString("sha256"))
                            && Objects.equals(actual.size(), saved.getLong("size"))
                            && actual.pageCount().equals(saved.getInteger("pageCount"))
                            && Objects.equals(actual.answerForFileId(), saved.getString("answerForFileId")),
                    "私有产物回执与结果清单不符", 422);
        }
        verifySources(work, execution, receipt, mapper);
    }

    private static void verifySources(TaskCenterRows.Work work, TaskCenterRows.Execution execution, JSONObject receipt, TaskCenterMapper mapper) {
        var spec = resolvedSpec(execution);
        var attachments = spec.getList("attachments", TaskCenterModels.InputAsset.class);
        var sources = receipt.getJSONArray("sources");
        var resolved = object(execution.resolvedInputSnapshotJson);
        var sourceRead = resolved.getJSONObject("sourceRead");
        var readFiles = sourceRead == null ? null : sourceRead.getJSONArray("files");
        check(attachments != null && !attachments.isEmpty() && attachments.size() <= 4 && sources != null
                        && readFiles != null && sources.size() == attachments.size() && readFiles.size() == attachments.size(),
                "科学举一反三须覆盖本轮全部冻结参考图", 422);
        var assets = mapper.assets(attachments.stream().map(ref -> number(ref.assetId())).toList());
        for (int i = 0; i < attachments.size(); i++) {
            var id = attachments.get(i).assetId();
            var actual = assets.stream().filter(a -> String.valueOf(a.assetId).equals(id)).findFirst().orElse(null);
            var read = readFiles.getJSONObject(i);
            var source = sources.getJSONObject(i);
            check(actual != null && input(actual, work.ownerUsername) && read != null && source != null
                            && id.equals(read.getString("assetId")) && Boolean.TRUE.equals(read.get("bytesVerified"))
                            && ("attachment-" + id).equals(source.getString("resourceId"))
                            && Objects.equals(actual.sha256, read.getString("sha256")) && Objects.equals(actual.sha256, source.getString("sha256"))
                            && Objects.equals(actual.contentType, read.getString("contentType"))
                            && Objects.equals(actual.contentType, source.getString("contentType"))
                            && Objects.equals(actual.fileSize, read.getLong("size")) && Objects.equals(actual.fileSize, source.getLong("size"))
                            && Integer.valueOf(1).equals(source.getInteger("pageCount")),
                    "参考图的归属、顺序或字节回执与本轮不符", 422);
        }
    }

    private static boolean input(TaskCenterRows.Asset asset, String owner) {
        return "READY".equals(asset.status) && owner.equals(asset.createBy)
                && TaskPrivateAssetPurpose.INPUT.equals(asset.purpose) && asset.contentType != null
                && IMAGE_TYPES.contains(asset.contentType) && asset.fileSize > 0 && sha(asset.sha256);
    }

    private static boolean sha(String value) {
        return value != null && value.matches("[a-f0-9]{64}");
    }
}
