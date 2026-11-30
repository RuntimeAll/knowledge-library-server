package com.ruoyi.knowledge.taskcenter;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/** An operator-pinned retry of one exact compatibility failure or mistaken input request. */
public record TaskCenterTechnicalRetryRequest(
        @NotBlank String operationKey, @NotBlank String executorId, @NotBlank String taskId,
        @NotBlank String submissionId, @NotBlank String expectedRowVersion, @NotBlank String requestId,
        @NotBlank String requestHash, @NotBlank String inputHash, @NotBlank String resolvedInputHash,
        @NotBlank String questionHash, @NotNull TaskCenterModels.ProductionCapability targetCapability,
        String sourceAssetId, String sourceGuidance) { }
