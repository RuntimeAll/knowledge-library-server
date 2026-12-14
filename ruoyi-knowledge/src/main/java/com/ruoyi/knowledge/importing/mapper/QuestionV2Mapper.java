package com.ruoyi.knowledge.importing.mapper;

import java.util.List;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** V2 columns are written only by the v2 route after the base question write. */
public interface QuestionV2Mapper {
    record PublicDraft(long rowVersion, String status, String subject, String stemHash, String recordJson,
                       Long revisionId, String difficultyCoefficient) {}

    @Select("""
        SELECT q.row_version,q.status,q.subject,q.stem_hash,q.v2_record_json AS record_json,r.id AS revision_id,q.difficulty_coefficient
        FROM kb_question q
        LEFT JOIN kb_question_content h ON h.public_question_id=q.id
        LEFT JOIN kb_question_content_revision r ON r.id=h.current_revision_id AND r.content_id=h.id
        WHERE q.id=#{id} FOR UPDATE
        """)
    PublicDraft lockPublicDraft(long id);

    @Update("""
        UPDATE kb_question SET v2_record_json=#{record},row_version=row_version+1,update_by=#{actor},update_time=NOW()
        WHERE id=#{id} AND row_version=#{version} AND status='DRAFT'
        """)
    int writePublicLinks(@Param("id") long id, @Param("version") long version,
                         @Param("record") String record, @Param("actor") String actor);

    @Delete("DELETE FROM kb_question_kp WHERE question_id=#{id}")
    int clearPublicPoints(long id);

    @Insert("""
        <script>
        INSERT INTO kb_question_kp(question_id,kp_id) VALUES
        <foreach collection="ids" item="point" separator=",">(#{id},#{point})</foreach>
        </script>
        """)
    int insertPublicPoints(@Param("id") long id, @Param("ids") List<Long> points);

    @Select("SELECT asset_id FROM kb_question_asset WHERE question_id=#{id} ORDER BY asset_id")
    List<Long> publicAssets(long id);

    @Select("""
        <script>
        SELECT COUNT(*) FROM kb_kp WHERE subject=#{subject} AND id IN
        <foreach collection="ids" item="id" open="(" close=")" separator=",">#{id}</foreach>
        </script>
        """)
    int countPointsBySubject(@Param("ids") List<Long> ids, @Param("subject") String subject);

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
