package com.ruoyi.knowledge.importing.dto;

import java.util.List;
import java.util.Map;

/** 资料侧录题信封。request 使用现有知识库导入契约，intake 按 clientKey 保存原件核对证据。 */
public record QuestionIntakeEnvelope(String schemaVersion, KbRecordsRequest request, List<Entry> intake,
                                     List<LocalResource> localResources) {
    public static final String SCHEMA = "question-intake/v1";

    public record Entry(String clientKey, SourceRef sourceRef, Boolean sourceHasFigure,
                        String missingKnowledgePointReason, String grade, String chapter,
                        List<String> commonErrors, List<String> tags, Map<String, String> extra) { }

    public record SourceRef(String input, String locator, String originalNumber, String sourceText) { }

    /** 本地资料包专用。HTTP 调用前，客户端必须将配图上传、绑定资产编号，再移除此清单。 */
    public record LocalResource(String key, String path, String sha256) { }
}
