package com.ruoyi.knowledge.importing.mapper;

import java.util.List;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** V2 columns are written only by the v2 route after the base question write. */
public interface QuestionV2Mapper {
    @Update("""
        UPDATE kb_question SET v2_record_json=#{record}, normalized_stem_text=#{indexText},
          methods_json=#{methods}, goal_types_json=#{goals}
        WHERE id=#{id} AND row_version=#{version}
        """)
    int writeQuestion(@Param("id") Long id, @Param("version") Long version,
                      @Param("record") String record, @Param("indexText") String indexText,
                      @Param("methods") String methods, @Param("goals") String goals);

    @Update("""
        UPDATE kb_question SET row_version=row_version+1, status='DRAFT', update_by=#{actor}, update_time=NOW()
        WHERE id=#{id} AND row_version=#{version}
        """)
    int advanceQuestion(@Param("id") Long id, @Param("version") Long version, @Param("actor") String actor);

    @Select("""
        <script>
        SELECT COUNT(*) FROM kb_outline_node n JOIN kb_outline o ON n.outline_id=o.id
        WHERE o.subject=#{subject} AND o.catalog_kind='TEXTBOOK' AND o.status='CONFIRMED' AND n.id IN
        <foreach collection="ids" item="id" open="(" close=")" separator=",">#{id}</foreach>
        </script>
        """)
    int countChaptersBySubject(@Param("ids") List<Long> ids, @Param("subject") String subject);

    @Update("UPDATE kb_question_source SET v2_part_scores_json=#{scores} WHERE id=#{id}")
    int writeScores(@Param("id") Long id, @Param("scores") String scores);
}
