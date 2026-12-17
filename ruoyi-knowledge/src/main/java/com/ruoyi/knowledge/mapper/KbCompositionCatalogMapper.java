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
            <if test="filters.sourceFiltered">
              AND EXISTS (
                SELECT 1
                FROM kb_material_reference_source ref
                LEFT JOIN kb_exam_source e ON e.source_id = ref.source_id
                LEFT JOIN kb_exam_source_detail ed ON ed.source_id = ref.source_id
                <if test="filters.examType != null">
                JOIN kb_source src ON src.id = ref.source_id AND src.source_kind = 'EXAM'
                </if>
                <if test="filters.textbookFiltered">
                LEFT JOIN kb_source_profile profile ON profile.source_id = ref.source_id
                LEFT JOIN kb_source_outline_scope scope ON scope.source_id = ref.source_id
                LEFT JOIN kb_outline o ON o.id = scope.outline_id
                  AND o.catalog_kind = 'TEXTBOOK' AND o.status = 'CONFIRMED'
                  AND (NULLIF(e.subject, '') IS NULL OR o.subject = e.subject)
                  AND (NULLIF(e.grade, '') IS NULL OR o.grade = e.grade OR e.grade = ELT(
                    FIELD(o.grade, 'G1', 'G2', 'G3', 'G4', 'G5', 'G6', 'G7', 'G8', 'G9'),
                    '一年级', '二年级', '三年级', '四年级', '五年级', '六年级', '七年级', '八年级', '九年级'))
                  AND (NULLIF(ed.term, '') IS NULL OR o.term = ed.term)
                </if>
                WHERE ref.material_id = m.id
                <if test="filters.subject != null">
                  AND COALESCE(NULLIF(e.subject, ''), o.subject, NULLIF(profile.subject, '')) = #{filters.subject}
                </if>
                <if test="filters.grade != null">
                  AND COALESCE(NULLIF(e.grade, ''), o.grade) IN (#{filters.grade}, #{filters.gradeLabel})
                </if>
                <if test="filters.term != null">
                  AND COALESCE(NULLIF(ed.term, ''), o.term) = #{filters.term}
                </if>
                <if test="filters.textbookVersion != null">
                  AND o.textbook_version = #{filters.textbookVersion}
                </if>
                <if test="filters.examYear != null">
                  AND COALESCE(ed.academic_year_start, e.exam_year) = #{filters.examYear}
                </if>
                <if test="filters.regionCode != null">
                  AND EXISTS (
                    SELECT 1 FROM kb_source_region region
                    WHERE region.source_id = ref.source_id
                      AND region.region_role IN ('EXAM_SCOPE', 'APPLICABLE', 'ORIGIN')
                      AND region.region_code IN
                      <foreach collection="regionCodes" item="code" open="(" separator="," close=")">
                        #{code}
                      </foreach>
                  )
                </if>
                <if test="filters.examType != null">
                  AND COALESCE(NULLIF(e.exam_type, ''), CASE
                    WHEN INSTR(src.title, '期末') &gt; 0 THEN 'FINAL'
                    WHEN INSTR(src.title, '期中') &gt; 0 THEN 'MIDTERM'
                    WHEN INSTR(src.title, '模拟') &gt; 0 THEN 'MOCK'
                  END) = #{filters.examType}
                </if>
              )
            </if>
            ORDER BY m.id DESC
            </script>
            """)
    List<KbCompositionQuery.Entry> list(@Param("filters") KbCompositionQuery.Filters filters,
            @Param("regionCodes") List<String> regionCodes);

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
