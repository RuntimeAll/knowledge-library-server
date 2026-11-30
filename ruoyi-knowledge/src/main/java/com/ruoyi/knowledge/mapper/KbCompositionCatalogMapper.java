package com.ruoyi.knowledge.mapper;

import java.util.List;

import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import com.ruoyi.knowledge.composition.KbCompositionQuery;

/** Read projection. Current structure and history each use their stored JSON. */
public interface KbCompositionCatalogMapper {
    @Select("""
            <script>
            SELECT m.id, m.title, JSON_UNQUOTE(JSON_EXTRACT(m.v2_structure_json, '$.type')) AS type,
                   JSON_UNQUOTE(JSON_EXTRACT(m.v2_structure_json, '$.status')) AS status,
                   m.v2_structure_version AS structureVersion,
                   JSON_LENGTH(m.v2_structure_json, '$.slots') AS positionCount,
                   JSON_UNQUOTE(JSON_EXTRACT(m.v2_structure_json, '$.scoringMode')) AS scoringMode,
                   (SELECT CASE WHEN COUNT(*) = 1 THEN MIN(r.source_id) END
                      FROM kb_material_reference_source r WHERE r.material_id = m.id) AS legacySourceId
            FROM kb_material m
            WHERE m.v2_structure_version IS NOT NULL
              AND m.v2_structure_json IS NOT NULL
            <if test="filters.title != null">AND INSTR(m.title, #{filters.title}) &gt; 0</if>
            <if test="filters.type != null">
              AND JSON_UNQUOTE(JSON_EXTRACT(m.v2_structure_json, '$.type')) = #{filters.type}
            </if>
            <if test="filters.status != null">
              AND JSON_UNQUOTE(JSON_EXTRACT(m.v2_structure_json, '$.status')) = #{filters.status}
            </if>
            ORDER BY m.id DESC
            </script>
            """)
    List<KbCompositionQuery.Entry> list(@Param("filters") KbCompositionQuery.Filters filters);

    @Select("""
            SELECT structure_version AS structureVersion,
                   JSON_UNQUOTE(JSON_EXTRACT(structure_json, '$.status')) AS status,
                   JSON_LENGTH(structure_json, '$.slots') AS positionCount,
                   created_at AS createdAt
            FROM kb_material_version
            WHERE material_id = #{id}
            ORDER BY structure_version DESC
            """)
    List<KbCompositionQuery.Version> versions(@Param("id") long id);
}
