package com.ruoyi.knowledge.mapper;

import com.ruoyi.knowledge.layout.KbTemplateArchivePreviewService.File;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

public interface KbTemplateArchivePreviewMapper {
    @Select("""
            <script>
            SELECT CAST(v.id AS CHAR) AS templateVersionId, v.version_no AS versionNo,
                   CAST(p.id AS CHAR) AS productId, p.title AS title,
                   CAST(a.asset_id AS CHAR) AS assetId, a.original_name AS fileName,
                   a.sha256 AS sha256, profile.audience_role AS audienceRole
            FROM kb_experience_version v
            JOIN kb_product p
              ON JSON_UNQUOTE(JSON_EXTRACT(p.snapshot_json, '$.v2Archive.templateRef.templateVersionId')) = CAST(v.id AS CHAR)
             AND JSON_UNQUOTE(JSON_EXTRACT(p.snapshot_json, '$.v2Archive.templateRef.templateId')) = CAST(v.experience_id AS CHAR)
             AND JSON_UNQUOTE(JSON_EXTRACT(p.snapshot_json, '$.v2Archive.templateRef.versionNo')) = CAST(v.version_no AS CHAR)
             AND JSON_UNQUOTE(JSON_EXTRACT(p.snapshot_json, '$.v2Archive.templateRef.definitionHash')) = v.definition_hash
            JOIN kb_product_profile profile ON profile.product_id = COALESCE(p.root_product_id, p.id)
            JOIN kb_asset a ON a.asset_id = p.asset_id
            WHERE v.experience_id = #{experienceId}
              AND v.status &lt;&gt; 'DRAFT'
              AND p.render_job_id IS NULL
              AND profile.audience_role IN ('STUDENT', 'COMBINED', 'INLINE_ANSWER')
              AND a.status = 'READY'
              AND a.content_type = 'application/pdf'
              AND a.sha256 = JSON_UNQUOTE(JSON_EXTRACT(p.snapshot_json, '$.v2Archive.fileSha256'))
              <if test="templateVersionId != null">AND v.id = #{templateVersionId}</if>
              <if test="productId != null">AND p.id = #{productId}</if>
            ORDER BY v.version_no DESC,
                     CASE profile.audience_role WHEN 'STUDENT' THEN 0 WHEN 'COMBINED' THEN 1 ELSE 2 END,
                     CASE WHEN profile.catalog_status = 'DRAFT' THEN 1 ELSE 0 END,
                     p.id DESC
            LIMIT 1
            </script>
            """)
    File find(@Param("experienceId") long experienceId, @Param("templateVersionId") Long templateVersionId,
            @Param("productId") Long productId);
}
