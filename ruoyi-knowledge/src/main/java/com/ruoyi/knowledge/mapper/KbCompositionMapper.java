package com.ruoyi.knowledge.mapper;

import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

public interface KbCompositionMapper {
    @Select("SELECT CAST(structure_json AS CHAR) FROM kb_material_version "
            + "WHERE material_id=#{id} AND structure_version=#{version}")
    String version(@Param("id") long id, @Param("version") int version);

    @Select("SELECT CAST(structure_json AS CHAR) FROM kb_material_version WHERE id=#{id}")
    String byReceipt(long id);

    @Select("SELECT v2_structure_version FROM kb_material WHERE id=#{id}")
    Integer currentVersion(long id);

    @Insert("INSERT INTO kb_material_version(material_id, structure_version, structure_json) "
            + "VALUES(#{materialId}, #{structureVersion}, #{structureJson})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(Version version);

    @Select("SELECT id FROM kb_material_version WHERE material_id=#{id} AND structure_version=#{version}")
    Long receiptId(@Param("id") long id, @Param("version") int version);

    @Update("UPDATE kb_material_version SET structure_json=#{structureJson} "
            + "WHERE material_id=#{materialId} AND structure_version=#{structureVersion} "
            + "AND JSON_UNQUOTE(JSON_EXTRACT(structure_json, '$.status'))='DRAFT'")
    int finalizeDraft(Version version);

    @Update("UPDATE kb_material SET v2_structure_version=#{version}, v2_structure_json=#{json},"
            + " title=#{title}, row_version=row_version+1, update_by=#{actor}, update_time=NOW() WHERE id=#{id}")
    int setCurrent(@Param("id") long id, @Param("version") int version, @Param("json") String json,
            @Param("title") String title, @Param("actor") String actor);

    @Select("SELECT EXISTS(SELECT 1 FROM kb_material_version WHERE material_id=#{id} "
            + "AND NOT (JSON_UNQUOTE(JSON_EXTRACT(structure_json, '$.status')) <=> 'DRAFT'))")
    boolean hasProtectedVersion(long id);

    @Select("SELECT EXISTS(SELECT 1 FROM kb_render_job WHERE material_id=#{id})")
    boolean hasRenderJob(long id);

    @Delete("DELETE FROM kb_material_version WHERE material_id=#{id} "
            + "AND JSON_UNQUOTE(JSON_EXTRACT(structure_json, '$.status'))='DRAFT'")
    int deleteDraftVersions(long id);

    @Select("SELECT CAST(v2_record_json AS CHAR) FROM kb_question WHERE id=#{id}")
    String questionRecord(long id);

    @Select("SELECT EXISTS(SELECT 1 FROM kb_outline_node WHERE id=#{id})")
    boolean hasOutlineNode(long id);

    @Select("SELECT EXISTS(SELECT 1 FROM kb_kp WHERE id=#{id})")
    boolean hasPoint(long id);

    final class Version {
        public Long id;
        public final long materialId;
        public final int structureVersion;
        public final String structureJson;

        public Version(long materialId, int structureVersion, String structureJson) {
            this.materialId = materialId;
            this.structureVersion = structureVersion;
            this.structureJson = structureJson;
        }
    }
}
