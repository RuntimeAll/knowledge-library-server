package com.ruoyi.knowledge.layout;

import com.alibaba.fastjson2.JSON;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.storage.domain.KbAsset;
import java.util.Objects;
import java.util.regex.Pattern;

/** Evidence for a PDF made from a published source template outside the native renderer. */
public record KbSourceTemplateArchive(
        TemplateRef templateRef, String sourceAssetId, String sourceSha256, String fileSha256, String role) {
    public record TemplateRef(String templateId, String templateVersionId, Integer versionNo, String definitionHash) {
        @JsonAnySetter
        public void rejectUnknown(String name, Object value) {
            throw new ServiceException("未定义源模板版本字段: " + name, 400);
        }
    }

    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern ID = Pattern.compile("[1-9][0-9]{0,18}");

    @JsonAnySetter
    public void rejectUnknown(String name, Object value) {
        throw new ServiceException("未定义源模板归档字段: " + name, 400);
    }

    public long validatedVersionId() {
        if (templateRef == null || templateRef.versionNo() == null || templateRef.versionNo() < 1
                || !sha256(templateRef.definitionHash()) || !sha256(sourceSha256) || !sha256(fileSha256)
                || !("STUDENT".equals(role) || "INLINE_ANSWER".equals(role))) {
            throw new ServiceException("源模板归档须提供完整版本、源文件和成品摘要及文件角色", 400);
        }
        positiveId(templateRef.templateId());
        positiveId(sourceAssetId);
        return positiveId(templateRef.templateVersionId());
    }

    public void verifyVersion(KbExperienceVersion version) {
        if (!KbSourceTemplateProtocol.matches(version) || !"PUBLISHED".equals(version.getStatus())
                || !templateRef.templateId().equals(Objects.toString(version.getExperienceId(), null))
                || !templateRef.templateVersionId().equals(Objects.toString(version.getId(), null))
                || !templateRef.versionNo().equals(version.getVersionNo())
                || !templateRef.definitionHash().equals(version.getDefinitionHash())) {
            throw new ServiceException("源模板版本与正式已发布定义不符", 409);
        }
        var source = version.getDefinition() == null ? null : version.getDefinition().getSource();
        if (source == null || KbLayoutProtocol.list(version.getAssets()).stream().noneMatch(asset ->
                Objects.equals(source.getEntryResourceKey(), asset.getResourceKey())
                        && "TEMPLATE_SOURCE".equals(asset.getAssetRole())
                        && sourceAssetId.equals(Objects.toString(asset.getAssetId(), null))
                        && sourceSha256.equals(asset.getSha256()))) {
            throw new ServiceException("源文件须匹配已发布模板的入口资源及摘要", 409);
        }
    }

    public void verifyFile(KbAsset asset, String audienceRole) {
        if (!role.equals(audienceRole) || asset == null || !"READY".equals(asset.getStatus())
                || !"application/pdf".equals(asset.getContentType()) || !fileSha256.equals(asset.getSha256())) {
            throw new ServiceException("成品PDF的实际摘要或角色与源模板归档不符", 409);
        }
    }

    public boolean sameSource(KbSourceTemplateArchive other) {
        return other != null && Objects.equals(templateRef, other.templateRef)
                && Objects.equals(sourceAssetId, other.sourceAssetId) && Objects.equals(sourceSha256, other.sourceSha256);
    }

    public static KbSourceTemplateArchive readSnapshot(String snapshotJson) {
        if (snapshotJson == null) return null;
        var stored = JSON.parseObject(snapshotJson);
        var archive = stored == null ? null : stored.getJSONObject("v2Archive");
        if (archive == null || !(archive.containsKey("sourceAssetId") || archive.containsKey("sourceSha256"))) {
            return null;
        }
        return archive.toJavaObject(KbSourceTemplateArchive.class);
    }

    private static long positiveId(String value) {
        if (value != null && ID.matcher(value).matches()) {
            try {
                return Long.parseLong(value);
            } catch (NumberFormatException overflow) {
                throw new ServiceException("源模板归档编号超出有效范围", 400);
            }
        }
        throw new ServiceException("源模板归档编号须为正整数", 400);
    }

    private static boolean sha256(String value) {
        return value != null && SHA256.matcher(value).matches();
    }
}
