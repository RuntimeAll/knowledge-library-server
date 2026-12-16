package com.ruoyi.knowledge.layout;

import java.util.List;

public interface IKbExperienceService {
    List<KbExperience> list(KbExperience query);

    KbExperience get(Long id);

    KbExperience create(KbExperience data);

    KbExperience update(KbExperience data);

    KbExperienceDeletionCheck.Result delete(Long[] ids);

    KbExperienceDeletionCheck deletionCheck(Long id);

    List<KbExperienceVersion> versions(Long id, String status);

    List<KbExperienceVersion> options();

    List<KbExperienceVersion> options(String taskType, String exerciseTypeCode);

    List<KbExperienceVersion> latest(String taskType, String exerciseTypeCode,
            String subject, String textbookVersion, String grade, String term);

    KbExperienceVersion version(Long id);

    KbExperienceVersion usableVersion(Long id);
    KbExperienceVersion usableVersionForArchive(Long catalogId, Long versionId);

    KbExperienceVersion createVersion(Long id, KbExperienceVersion data);

    KbExperienceVersion updateVersion(Long id, KbExperienceVersion data);

    KbExperienceVersion publish(Long id, Long rowVersion, String actor);

    default KbExperienceVersion publish(Long id, Long rowVersion, String actor, String expectedDefinitionHash) {
        return publish(id, rowVersion, actor);
    }

    void deleteVersion(Long id);
}
