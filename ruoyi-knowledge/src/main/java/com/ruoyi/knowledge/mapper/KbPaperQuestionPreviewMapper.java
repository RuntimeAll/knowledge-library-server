package com.ruoyi.knowledge.mapper;

import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

public interface KbPaperQuestionPreviewMapper {
    @Select("""
            SELECT EXISTS (
                SELECT 1
                FROM kb_material m
                JOIN kb_material_reference_source r ON r.material_id = m.id
                JOIN kb_source s ON s.id = r.source_id AND s.source_kind = 'EXAM'
                JOIN kb_exam_source e ON e.source_id = s.id AND e.authenticity_status != 'REJECTED'
                WHERE m.id = #{id} AND m.v2_structure_version = #{version}
            )
            """)
    boolean hasCataloguedExamSource(@Param("id") long id, @Param("version") int version);
}
