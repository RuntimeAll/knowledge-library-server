package com.ruoyi.knowledge.mapper;

import com.ruoyi.knowledge.teachergrading.TeacherGradingSourceModels.Source;
import java.util.List;
import org.apache.ibatis.annotations.Param;

public interface TeacherGradingSourceMapper {
    List<Source> list(@Param("owner") String owner);

    Source lockConfirmed(@Param("owner") String owner, @Param("taskId") String taskId);
}
