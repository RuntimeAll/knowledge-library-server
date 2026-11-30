package com.ruoyi.knowledge.taskcenter;

import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.knowledge.taskcenter.mapper.TaskCenterMapper;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.check;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.number;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.object;

/** Fixed operator-approved Mac fallback. User scope and confirmed task specification stay intact. */
final class TaskCenterCompatibility {
    static final String MAPPING = "prd103-teaching-compat";
    private static final Map<String, String> MIME = Map.of("PDF", "application/pdf", "HTML", "text/html",
            "JSON", "application/json", "TEXT", "text/plain", "TXT", "text/plain");

    private TaskCenterCompatibility() { }

    static boolean validTaskType(String type) {
        return type != null && type.matches("[A-Z][A-Z0-9_]{0,31}") && !"COMPAT".equals(type) && !"AUTO".equals(type);
    }

    static boolean enabled(TaskCenterRows.Work work, JSONObject spec) {
        if (spec == null || !validTaskType(work.taskType) || !work.taskType.equals(spec.getString("taskType"))) { return false; }
        var capability = spec.getJSONObject("productionCapabilityRef");
        return capability != null && MAPPING.equals(capability.getString("mappingId"));
    }

    static void verifyPublish(TaskCenterModels.Spec spec, boolean productReference) {
        boolean hasText = spec.requirements() != null && !spec.requirements().isBlank();
        boolean hasAttachments = spec.attachments() != null && !spec.attachments().isEmpty();
        check(hasText || hasAttachments || productReference && spec.raw().get("referenceProduct") != null,
                "请填写制作要求，或加入本人的参考资料", 400);
        check(spec.deliverables().stream().allMatch(output -> MIME.containsKey(output.format())),
                "通用制作支持 PDF、HTML、JSON 或纯文本交付", 400);
    }

    static void verifyResult(TaskCenterRows.Work work, TaskCenterRows.Execution execution, JSONObject spec,
            TaskCenterModels.Manifest manifest, List<TaskCenterModels.ManifestFile> files, TaskCenterMapper mapper) {
        var outputs = spec.getList("deliverables", TaskCenterModels.Deliverable.class);
        check(outputs != null && !outputs.isEmpty() && files.size() == outputs.size()
                        && "PASSED".equals(manifest.selfCheck().status()),
                "制作结果须通过核对并覆盖本轮确认的交付", 422);
        var byKey = new java.util.HashMap<String, TaskCenterModels.ManifestFile>();
        for (int i = 0; i < files.size(); i++) { byKey.put(outputs.get(i).key(), files.get(i)); }
        var receipt = manifest.knowledgeReceipt().structuredContent();
        check(receipt != null && "owner-teaching-compat-archive/v1".equals(receipt.getString("schemaVersion"))
                        && "OWNER_TASK".equals(receipt.getString("scope")) && Boolean.FALSE.equals(receipt.get("sharedCatalog"))
                        && "TEACHING_COMPAT".equals(receipt.getString("executionMode")) && work.taskType.equals(receipt.getString("taskType")),
                "制作结果须保存在本人的原任务类型范围内", 422);
        var review = receipt.getJSONObject("independentReview");
        check(review != null && "SEPARATE_MODEL_CONTEXT".equals(review.getString("method"))
                        && sha(review.getString("candidateSha256")) && sha(review.getString("evidenceSha256")),
                "缺少当前成品的独立复核依据", 422);
        var staged = receipt.getJSONArray("stagedAssets");
        check(staged != null && staged.size() == files.size()
                        && files.stream().map(TaskCenterModels.ManifestFile::assetId).distinct().count() == files.size(),
                "成品上传清单与本轮文件不符", 422);
        for (int i = 0; i < files.size(); i++) {
            var actual = files.get(i);
            var expected = outputs.get(i);
            var main = expected.answerFor() == null ? null : byKey.get(expected.answerFor());
            var saved = staged.getJSONObject(i);
            check(actual.role().equals(expected.role()) && actual.contentType().equals(MIME.get(expected.format()))
                            && actual.size() > 0 && (!"PDF".equals(expected.format())
                                || actual.pageCount() != null && actual.pageCount() > 0)
                            && Objects.equals(actual.answerForFileId(), main == null ? null : main.fileId())
                            && saved != null && actual.fileId().equals(saved.getString("fileId"))
                            && actual.assetId().equals(saved.getString("assetId")) && actual.role().equals(saved.getString("role"))
                            && actual.contentType().equals(saved.getString("contentType"))
                            && Objects.equals(actual.sha256(), saved.getString("sha256"))
                            && Objects.equals(actual.size(), saved.getLong("size"))
                            && Objects.equals(actual.pageCount(), saved.getInteger("pageCount"))
                            && Objects.equals(actual.answerForFileId(), saved.getString("answerForFileId")),
                    "成品角色、配套或上传字节与确认规格不符", 422);
        }
        verifySources(work, execution, spec, receipt, mapper);
    }

    private static boolean sha(String value) {
        return value != null && value.matches("[a-f0-9]{64}");
    }

    private static void verifySources(TaskCenterRows.Work work, TaskCenterRows.Execution execution, JSONObject spec,
            JSONObject receipt, TaskCenterMapper mapper) {
        var attachments = spec.getList("attachments", TaskCenterModels.InputAsset.class);
        var sources = receipt.getJSONArray("sources");
        int count = attachments == null ? 0 : attachments.size();
        check(sources != null && sources.size() == count, "结果须覆盖本轮冻结的所有上传参考", 422);
        if (count == 0) { return; }
        var sourceRead = object(execution.resolvedInputSnapshotJson).getJSONObject("sourceRead");
        var readFiles = sourceRead == null ? null : sourceRead.getJSONArray("files");
        check(readFiles != null && readFiles.size() == count, "缺少本轮准确的原始附件回执", 422);
        var assets = mapper.assets(attachments.stream().map(ref -> number(ref.assetId())).toList());
        for (int i = 0; i < count; i++) {
            var id = attachments.get(i).assetId();
            var asset = assets.stream().filter(a -> String.valueOf(a.assetId).equals(id)).findFirst().orElse(null);
            var read = readFiles.getJSONObject(i);
            var source = sources.getJSONObject(i);
            check(asset != null && "READY".equals(asset.status) && work.ownerUsername.equals(asset.createBy)
                            && read != null && source != null && id.equals(read.getString("assetId"))
                            && Boolean.TRUE.equals(read.get("bytesVerified")) && ("attachment-" + id).equals(source.getString("resourceId"))
                            && asset.sha256 != null && asset.sha256.equals(read.getString("sha256"))
                            && asset.sha256.equals(source.getString("sha256"))
                            && Objects.equals(asset.contentType, read.getString("contentType"))
                            && Objects.equals(asset.contentType, source.getString("contentType"))
                            && Objects.equals(asset.fileSize, read.getLong("size")) && Objects.equals(asset.fileSize, source.getLong("size")),
                    "参考资料归属、顺序或字节与本轮不符", 422);
        }
    }
}
