package com.ruoyi.knowledge.mapper;

import com.ruoyi.knowledge.layout.*;

import org.apache.ibatis.annotations.Param;

import java.util.List;

public interface KbLayoutMapper {
    List<KbExperience> experiences(KbExperience query);

    KbExperience experience(Long id);

    KbExperience lockExperience(Long id);

    int insertExperience(KbExperience row);

    int updateExperience(KbExperience row);

    int archiveExperience(@Param("id") Long id, @Param("actor") String actor);

    int deleteExperience(Long id);

    List<KbExperienceVersion> versions(
            @Param("experienceId") Long id, @Param("status") String status);

    List<KbExperienceVersion> lockVersionsForDeletion(@Param("experienceId") Long experienceId);
    List<KbExperienceVersion> options();

    KbExperienceVersion version(Long id);

    @org.apache.ibatis.annotations.Select("SELECT id FROM kb_experience_version "
            + "WHERE experience_id=#{experienceId} AND version_no=#{versionNo}")
    Long selectV2ProductTemplateVersion(@Param("experienceId") long experienceId, @Param("versionNo") int versionNo);

    KbExperienceVersion lockVersion(Long id);

    int nextVersion(Long id);
    KbExperienceVersion findVersionBySaveKey(@Param("experienceId") Long id, @Param("actor") String actor,
                                            @Param("key") String key);

    int insertVersion(KbExperienceVersion row);

    int updateVersion(KbExperienceVersion row);

    int publishVersion(KbExperienceVersion row);

    int deleteVersion(Long id);
    int deleteUnusedDirectoryVersion(Long id);

    List<KbLayoutAsset> versionAssets(Long id);

    int insertVersionAsset(KbLayoutAsset row);

    int deleteVersionAssets(Long id);

    long versionJobs(Long id);
    long versionSubmissions(Long id);

    List<KbRenderJob> jobs(KbRenderJob query);

    KbRenderJob job(Long id);

    KbRenderJob lockJob(Long id);

    KbRenderJob lockOwnedJob(@Param("id") Long id, @Param("token") String token);

    KbRenderJob ownKey(@Param("actorUserId") Long actor, @Param("key") String key);

    KbRenderJob lockOwnKey(@Param("actorUserId") Long actor, @Param("key") String key);

    List<Long> questionSourceIds(@Param("questionIds") List<Long> questionIds);

    Long lockSource(Long id);

    int insertJob(KbRenderJob row);

    List<KbRenderItem> items(Long id);

    int insertItem(KbRenderItem row);

    List<KbLayoutAsset> jobAssets(Long id);

    int insertJobAsset(KbLayoutAsset row);

    List<KbRenderOutput> outputs(Long id);

    Long nextJob();

    @org.apache.ibatis.annotations.Select("SELECT id FROM kb_render_job WHERE "
            + "(status = 'QUEUED' OR (status = 'RUNNING' AND lease_until < NOW())) "
            + "AND JSON_UNQUOTE(JSON_EXTRACT(config_snapshot_json, '$.request.testRunId')) = #{runId} "
            + "ORDER BY id LIMIT 1")
    Long nextTestJob(@Param("runId") String runId);

    int claim(KbRenderJob row);

    int heartbeat(KbRenderJob row);

    int finish(KbRenderJob row);

    int retry(KbRenderJob row);

    int deleteItems(Long id);

    int deleteJobAssets(Long id);

    int deleteJob(Long id);

    List<KbRenderJob> assetJobs(Long assetId);
}
