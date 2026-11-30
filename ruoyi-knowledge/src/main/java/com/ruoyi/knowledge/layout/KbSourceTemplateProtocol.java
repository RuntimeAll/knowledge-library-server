package com.ruoyi.knowledge.layout;

import com.ruoyi.common.exception.ServiceException;
import java.util.HashSet;
import java.util.Set;

/** Storage-only source template validation, deliberately separate from native print layout. */
final class KbSourceTemplateProtocol {
    static final String SCHEMA = "kb-source-template/v1";
    static final String EXPERIENCE_TYPE = "SOURCE_TEMPLATE";
    private static final Set<String> OUTPUT_FORMATS =
            Set.of("PDF", "HTML", "JSON", "PNG", "JPG", "DOCX", "TXT");

    private KbSourceTemplateProtocol() {}

    static boolean matches(KbExperienceVersion version) {
        return SCHEMA.equals(version.getSchemaVersion());
    }

    static void definition(KbExperienceVersion version) {
        var definition = version.getDefinition();
        if (definition.getHtml() != null || definition.getCss() != null
                || definition.getPage() != null || definition.getOrganization() != null
                || definition.getContent() != null) {
            throw new ServiceException("源模板不能混用原生打印版式字段", 400);
        }
        var source = definition.getSource();
        if (source == null) {
            throw new ServiceException("缺少源模板source定义", 400);
        }
        KbLayoutProtocol.key(source.getEntryResourceKey(), 128);
        KbLayoutProtocol.key(source.getManifestResourceKey(), 128);
        if (source.getInstructionResourceKey() != null) {
            KbLayoutProtocol.key(source.getInstructionResourceKey(), 128);
        }
        var formats = KbLayoutProtocol.list(source.getOutputFormats());
        if (formats.isEmpty() || formats.size() > 8
                || new HashSet<>(formats).size() != formats.size()
                || formats.stream().anyMatch(value -> value == null || !OUTPUT_FORMATS.contains(value))) {
            throw new ServiceException("源模板输出格式须为1至8项不重复的受支持格式", 400);
        }
        if (KbLayoutProtocol.list(version.getApplicability()).isEmpty()) {
            throw new ServiceException("源模板须配置至少一种适用组合", 400);
        }
        if (KbLayoutProtocol.list(version.getAssets()).size() > 64) {
            throw new ServiceException("源模板最多64项资源", 400);
        }
    }

    static void resources(KbExperienceVersion version, Set<String> resourceKeys) {
        var source = version.getDefinition().getSource();
        requireResource(resourceKeys, source.getEntryResourceKey());
        requireResource(resourceKeys, source.getManifestResourceKey());
        if (source.getInstructionResourceKey() != null) {
            requireResource(resourceKeys, source.getInstructionResourceKey());
        }
    }

    private static void requireResource(Set<String> keys, String key) {
        if (!keys.contains(key)) {
            throw new ServiceException("源模板缺少资源：" + key, 400);
        }
    }

    static void experienceType(KbExperienceVersion version, String type) {
        String expected = matches(version) ? EXPERIENCE_TYPE : "LAYOUT";
        if (!expected.equals(type)) {
            throw new ServiceException("模板协议与经验类型不匹配", 400);
        }
    }
}
