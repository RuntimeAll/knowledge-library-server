package com.ruoyi.knowledge.mapper;

import com.ruoyi.knowledge.composition.KbCompositionPreviewService.File;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

public interface KbCompositionPreviewMapper {
    @Select("""
            <script>
            SELECT CAST(j.id AS CHAR) AS jobId, NULL AS assetId, NULL AS productId,
                   p.render_output_key AS outputKey, a.original_name AS fileName
            FROM kb_render_job j
            JOIN kb_product p ON p.render_job_id = j.id
            JOIN kb_asset a ON a.asset_id = p.asset_id
            WHERE j.material_id = #{id} AND j.status = 'SUCCEEDED'
              AND a.status = 'READY' AND a.content_type = 'application/pdf'
              AND p.render_output_key IN ('STUDENT', 'INLINE_ANSWER')
              <if test="actorId != null">AND j.actor_user_id = #{actorId}</if>
              <choose>
                <when test="structureVersion != null">
                  AND JSON_UNQUOTE(JSON_EXTRACT(j.config_snapshot_json, '$.productV2.compositionRef.compositionId'))
                      = CAST(#{id} AS CHAR)
                  AND JSON_UNQUOTE(JSON_EXTRACT(j.config_snapshot_json, '$.productV2.compositionRef.structureVersion'))
                      = CAST(#{structureVersion} AS CHAR)
                </when>
                <otherwise>
                  AND j.material_row_version = #{rowVersion}
                  AND JSON_EXTRACT(j.config_snapshot_json, '$.productV2.compositionRef') IS NULL
                </otherwise>
              </choose>
            ORDER BY CASE WHEN p.render_output_key = 'STUDENT' THEN 0 ELSE 1 END, j.id DESC, p.id DESC
            LIMIT 1
            </script>
            """)
    File findRendered(@Param("id") long id, @Param("structureVersion") Integer structureVersion,
              @Param("rowVersion") Long rowVersion, @Param("actorId") Long actorId);
    @Select("""
            <script>
            SELECT NULL AS jobId, CAST(a.asset_id AS CHAR) AS assetId, CAST(p.id AS CHAR) AS productId,
                   profile.audience_role AS outputKey, a.original_name AS fileName
            FROM kb_product p
            JOIN kb_product_profile profile ON profile.product_id = p.id
            JOIN kb_asset a ON a.asset_id = p.asset_id
            WHERE p.material_id = #{id} AND p.render_job_id IS NULL
              AND a.status = 'READY' AND a.content_type = 'application/pdf'
              AND profile.audience_role IN ('STUDENT', 'COMBINED', 'INLINE_ANSWER')
              AND NOT EXISTS (SELECT 1 FROM kb_render_job_asset ra
                              WHERE ra.asset_id = a.asset_id AND ra.asset_role IN ('OUTPUT_PDF', 'OUTPUT_PACKAGE'))
              <choose>
                <when test="structureVersion != null">
                  AND JSON_UNQUOTE(JSON_EXTRACT(p.snapshot_json, '$.v2Archive.compositionRef.compositionId'))
                      = CAST(#{id} AS CHAR)
                  AND JSON_UNQUOTE(JSON_EXTRACT(p.snapshot_json, '$.v2Archive.compositionRef.structureVersion'))
                      = CAST(#{structureVersion} AS CHAR)
                  AND JSON_UNQUOTE(JSON_EXTRACT(p.snapshot_json, '$.v2Archive.fileSha256')) = a.sha256
                </when>
                <otherwise>
                  AND JSON_EXTRACT(p.snapshot_json, '$.v2Archive.compositionRef') IS NULL
                  AND JSON_UNQUOTE(JSON_EXTRACT(p.snapshot_json, '$.materialId')) = CAST(#{id} AS CHAR)
                  AND JSON_UNQUOTE(JSON_EXTRACT(p.snapshot_json, '$.materialRowVersion')) = CAST(#{rowVersion} AS CHAR)
                </otherwise>
              </choose>
            ORDER BY CASE profile.audience_role WHEN 'STUDENT' THEN 0 WHEN 'COMBINED' THEN 1 ELSE 2 END, p.id DESC
            LIMIT 1
            </script>
            """)
    File findArchived(@Param("id") long id, @Param("structureVersion") Integer structureVersion,
                      @Param("rowVersion") Long rowVersion);
}
