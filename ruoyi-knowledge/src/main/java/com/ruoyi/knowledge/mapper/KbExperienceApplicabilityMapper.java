package com.ruoyi.knowledge.mapper;

import com.ruoyi.knowledge.layout.KbExperienceApplicability;
import com.ruoyi.knowledge.layout.KbExperienceVersion;
import java.util.List;
import org.apache.ibatis.annotations.Param;

public interface KbExperienceApplicabilityMapper {
    List<KbExperienceApplicability> listForVersions(@Param("versionIds") List<Long> versionIds);
    List<KbExperienceVersion> options(@Param("taskType") String taskType,
            @Param("exerciseTypeCode") String exerciseTypeCode);
    record Latest(String taskType, String exerciseTypeCode, Long experienceId,
            String subject, String textbookVersion, String grade, String term) { }
    List<KbExperienceVersion> latest(Latest query);
    int deleteForVersion(Long versionId);
    int insert(KbExperienceApplicability row);
}
