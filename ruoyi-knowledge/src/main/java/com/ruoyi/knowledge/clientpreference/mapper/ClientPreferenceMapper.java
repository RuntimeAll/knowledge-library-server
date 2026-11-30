package com.ruoyi.knowledge.clientpreference.mapper;

import com.ruoyi.knowledge.clientpreference.ClientPreferenceModels;
import org.apache.ibatis.annotations.Param;

public interface ClientPreferenceMapper {
    ClientPreferenceModels.Row get(long userId);
    ClientPreferenceModels.Row lock(long userId);
    void ensure(long userId);
    int update(@Param("row") ClientPreferenceModels.Row row, @Param("expected") long expected);
    int updateWorkspace(@Param("row") ClientPreferenceModels.Row row, @Param("expected") long expected);
}
