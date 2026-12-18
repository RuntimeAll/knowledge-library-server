package com.ruoyi.knowledge.importing.mapper;

import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

public interface ReviewedQuestionRevisionMapper {
    @Update("""
        UPDATE kb_question
           SET v2_record_json=#{recordJson}, difficulty=#{difficulty}, answer_html=#{answerHtml},
               analysis_html=#{analysisHtml}, status='READY', row_version=row_version+1,
               update_by=#{actor}, update_time=NOW()
         WHERE id=#{id} AND row_version=#{rowVersion} AND status IN ('READY','DRAFT')
        """)
    int write(@Param("id") long id, @Param("rowVersion") long rowVersion, @Param("recordJson") String recordJson,
            @Param("difficulty") String difficulty, @Param("answerHtml") String answerHtml,
            @Param("analysisHtml") String analysisHtml, @Param("actor") String actor);

    @Select("""
        SELECT COUNT(*)
          FROM kb_question q
          JOIN JSON_TABLE(q.v2_record_json, '$.metadata.chapterRefs[*]' COLUMNS(
               node_id BIGINT PATH '$.nodeId', role VARCHAR(16) PATH '$.role')) r
         WHERE q.id=#{questionId} AND NOT EXISTS (
           SELECT 1 FROM kb_outline_node n
           JOIN kb_outline o ON o.id=n.outline_id
           JOIN kb_outline_node_kp nk ON nk.node_id=n.id
           JOIN kb_kp_outline ko ON ko.outline_id=o.id AND ko.kp_id=nk.kp_id
           JOIN kb_question_kp qk ON qk.kp_id=nk.kp_id AND qk.question_id=q.id
           WHERE n.id=r.node_id AND o.subject=q.subject AND o.catalog_kind='TEXTBOOK' AND o.status='CONFIRMED'
             AND (r.role<>'PRIMARY' OR JSON_EXTRACT(q.v2_record_json,'$.metadata.primaryKpId') IS NULL
                  OR nk.kp_id=CAST(q.v2_record_json->>'$.metadata.primaryKpId' AS UNSIGNED))
         )
        """)
    int invalidChapters(long questionId);
}
