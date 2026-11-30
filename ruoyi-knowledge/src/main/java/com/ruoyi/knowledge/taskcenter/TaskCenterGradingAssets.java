package com.ruoyi.knowledge.taskcenter;

import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.knowledge.storage.TaskPrivateAssetPurpose;
import java.util.List;

import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.check;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.hashText;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.key;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.object;

/** Only grading rounds with a server-frozen production capability use private result uploads. */
final class TaskCenterGradingAssets {
    private TaskCenterGradingAssets() { }

    static boolean enabled(TaskCenterRows.Work work, JSONObject spec) {
        return "GRADING".equals(work.taskType) && spec != null && spec.getJSONObject("productionCapabilityRef") != null;
    }

    static boolean enabled(TaskCenterRows.Work work, TaskCenterRows.Execution execution) {
        if (!"GRADING".equals(work.taskType)) { return false; }
        var resolved = object(execution.resolvedInputSnapshotJson);
        var envelope = resolved == null ? null : resolved.getJSONObject("inputEnvelope");
        return envelope != null && enabled(work, envelope.getJSONObject("spec"));
    }

    static String externalKey(String executionId, String operationKey) {
        return "tc:" + hashText(executionId + ":" + key(operationKey));
    }

    static void checkUploadKey(String operationKey) {
        check(operationKey != null && operationKey.matches("file-[A-Za-z0-9_-]{1,36}"),
                "私有产物上传键须绑定本轮文件标识", 400);
    }

    static void checkFile(String executionId, TaskCenterModels.ManifestFile file, TaskCenterRows.Asset asset) {
        check(TaskPrivateAssetPurpose.RESULT.equals(asset.purpose)
                && externalKey(executionId, "file-" + file.fileId()).equals(asset.externalKey),
                "文件须是本轮上传的私有成品", 422);
        check(file.productId() == null, "私有产物不得引用共享成品", 422);
    }

    static void checkReceipt(TaskCenterModels.KnowledgeReceipt receipt) {
        check(receipt.productWorkId() == null && receipt.productVersionId() == null
                && empty(receipt.sourceIds()) && empty(receipt.questionIds()),
                "私有回执不得关联共享成品、来源或题库", 422);
    }

    private static boolean empty(List<String> values) {
        return values == null || values.isEmpty();
    }
}
