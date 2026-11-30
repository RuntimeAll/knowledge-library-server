package com.ruoyi.knowledge.storage;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.storage.domain.KbAsset;

/** Persisted scope for task attachments and private grading outputs. */
public final class TaskPrivateAssetPurpose {
    public static final String INPUT = "TASK_PRIVATE_INPUT";
    public static final String RESULT = "TASK_PRIVATE_RESULT";

    private TaskPrivateAssetPurpose() { }

    static KbAsset requireGeneric(KbAsset asset) {
        if (INPUT.equals(asset.getPurpose()) || RESULT.equals(asset.getPurpose())) {
            throw new ServiceException("任务文件仅能通过授权的任务入口取用", 403);
        }
        return asset;
    }
}
