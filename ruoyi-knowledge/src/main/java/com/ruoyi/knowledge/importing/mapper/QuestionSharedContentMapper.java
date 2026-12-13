package com.ruoyi.knowledge.importing.mapper;

import java.util.List;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

public interface QuestionSharedContentMapper {
    record Head(long id, Long revisionId, String contentHash, Integer difficultyLevel, String difficultySource,
                String contextType) {}
    record Kp(long kpId, int seq, String role) {}
    record Chapter(long nodeId, int seq, String role) {}
    record Method(int seq, String name, String code, String role) {}
    record Goal(int seq, String value, String code) {}
    record Part(String key, int seq, String type, String stem, String stemHtml, String answerHtml, String analysisHtml) {}
    record Option(String part, String key, int seq, String text, String html) {}

    final class Revision {
        public Long id;
        public final long contentId;
        public final long version;
        public final String hash;
        public final String stemHash;
        public final String snapshot;
        public final String actor;

        public Revision(long contentId, long version, String hash, String stemHash, String snapshot, String actor) {
            this.contentId = contentId;
            this.version = version;
            this.hash = hash;
            this.stemHash = stemHash;
            this.snapshot = snapshot;
            this.actor = actor;
        }
    }

    @Select("SELECT id, current_revision_id, content_hash, difficulty_level, difficulty_source, context_type FROM kb_question_content WHERE public_question_id=#{id}")
    Head publicHead(long id);

    @Select("SELECT id, current_revision_id, content_hash, difficulty_level, difficulty_source, context_type FROM kb_question_content WHERE personal_question_id=#{id}")
    Head personalHead(long id);

    @Insert("INSERT INTO kb_question_content(public_question_id,personal_question_id) VALUES(#{publicId},#{personalId})")
    int insert(@Param("publicId") Long publicId, @Param("personalId") Long personalId);

    @Select("SELECT snapshot_json FROM kb_question_content_revision WHERE content_id=#{contentId} AND id=#{revisionId}")
    String revision(@Param("contentId") long contentId, @Param("revisionId") long revisionId);

    @Insert("""
        INSERT INTO kb_question_content_revision(content_id,observed_row_version,content_hash,stem_hash,snapshot_json,create_by)
        VALUES(#{contentId},#{version},#{hash},#{stemHash},#{snapshot},#{actor})
        """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insertRevision(Revision value);

    @Update("""
        UPDATE kb_question_content SET current_revision_id=#{revision}, content_hash=#{hash},
          difficulty_level=#{level}, difficulty_source=#{source}, context_type=#{context}
        WHERE id=#{id} AND EXISTS(SELECT 1 FROM kb_question_content_revision
                                  WHERE content_id=#{id} AND id=#{revision})
        """)
    int update(@Param("id") long id, @Param("revision") long revision, @Param("hash") String hash,
               @Param("level") Integer level, @Param("source") String source, @Param("context") String context);

    @Select("SELECT kp_id,seq,role FROM kb_question_content_kp WHERE content_id=#{id} ORDER BY seq")
    List<Kp> kps(long id);
    @Select("SELECT outline_node_id,seq,role FROM kb_question_content_chapter WHERE content_id=#{id} ORDER BY seq")
    List<Chapter> chapters(long id);
    @Select("SELECT seq,name,method_code,role FROM kb_question_content_method WHERE content_id=#{id} ORDER BY seq")
    List<Method> methods(long id);
    @Select("SELECT seq,goal_value,goal_code FROM kb_question_content_goal WHERE content_id=#{id} ORDER BY seq")
    List<Goal> goals(long id);
    @Select("""
        SELECT part_key,seq,question_type,stem_text,stem_html,answer_html,analysis_html
        FROM kb_question_content_part WHERE content_id=#{id} ORDER BY seq
        """)
    List<Part> parts(long id);
    @Select("""
        SELECT part_key,option_key,seq,option_text,option_html FROM kb_question_content_option
        WHERE content_id=#{id} ORDER BY owner_key,seq
        """)
    List<Option> options(long id);

    @Select("SELECT asset_id FROM kb_question_content_asset WHERE content_id=#{id} ORDER BY asset_id")
    List<Long> assets(long id);

    @Delete("DELETE FROM kb_question_content_kp WHERE content_id=#{id}") int clearKps(long id);
    @Delete("DELETE FROM kb_question_content_chapter WHERE content_id=#{id}") int clearChapters(long id);
    @Delete("DELETE FROM kb_question_content_method WHERE content_id=#{id}") int clearMethods(long id);
    @Delete("DELETE FROM kb_question_content_goal WHERE content_id=#{id}") int clearGoals(long id);
    @Delete("DELETE FROM kb_question_content_option WHERE content_id=#{id}") int clearOptions(long id);
    @Delete("DELETE FROM kb_question_content_part WHERE content_id=#{id}") int clearParts(long id);
    @Delete("DELETE FROM kb_question_content_asset WHERE content_id=#{id}") int clearAssets(long id);

    @Insert("""
        <script>INSERT INTO kb_question_content_kp(content_id,kp_id,seq,role) VALUES
        <foreach collection="rows" item="r" separator=",">(#{id},#{r.kpId},#{r.seq},#{r.role})</foreach></script>
        """)
    int insertKps(@Param("id") long id, @Param("rows") List<Kp> rows);

    @Insert("""
        <script>INSERT INTO kb_question_content_chapter(content_id,outline_node_id,seq,role) VALUES
        <foreach collection="rows" item="r" separator=",">(#{id},#{r.nodeId},#{r.seq},#{r.role})</foreach></script>
        """)
    int insertChapters(@Param("id") long id, @Param("rows") List<Chapter> rows);

    @Insert("""
        <script>INSERT INTO kb_question_content_method(content_id,seq,name,method_code,role) VALUES
        <foreach collection="rows" item="r" separator=",">(#{id},#{r.seq},#{r.name},#{r.code},#{r.role})</foreach></script>
        """)
    int insertMethods(@Param("id") long id, @Param("rows") List<Method> rows);

    @Insert("""
        <script>INSERT INTO kb_question_content_goal(content_id,seq,goal_value,goal_code) VALUES
        <foreach collection="rows" item="r" separator=",">(#{id},#{r.seq},#{r.value},#{r.code})</foreach></script>
        """)
    int insertGoals(@Param("id") long id, @Param("rows") List<Goal> rows);

    @Insert("""
        <script>INSERT INTO kb_question_content_part(content_id,part_key,seq,question_type,stem_text,stem_html,answer_html,analysis_html) VALUES
        <foreach collection="rows" item="r" separator=",">
          (#{id},#{r.key},#{r.seq},#{r.type},#{r.stem},#{r.stemHtml},#{r.answerHtml},#{r.analysisHtml})
        </foreach></script>
        """)
    int insertParts(@Param("id") long id, @Param("rows") List<Part> rows);

    @Insert("""
        <script>INSERT INTO kb_question_content_option(content_id,part_key,option_key,seq,option_text,option_html) VALUES
        <foreach collection="rows" item="r" separator=",">(#{id},#{r.part},#{r.key},#{r.seq},#{r.text},#{r.html})</foreach></script>
        """)
    int insertOptions(@Param("id") long id, @Param("rows") List<Option> rows);

    @Insert("""
        <script>INSERT INTO kb_question_content_asset(content_id,asset_id) VALUES
        <foreach collection="ids" item="asset" separator=",">(#{id},#{asset})</foreach></script>
        """)
    int insertAssets(@Param("id") long id, @Param("ids") List<Long> ids);

    @Insert("""
        <script>INSERT INTO kb_question_content_revision_asset(revision_id,asset_id) VALUES
        <foreach collection="ids" item="asset" separator=",">(#{revision},#{asset})</foreach></script>
        """)
    int insertRevisionAssets(@Param("revision") long revision, @Param("ids") List<Long> ids);
}
