package com.ruoyi.knowledge.mapper;

import com.ruoyi.knowledge.personalstudent.PersonalStudentModels.Row;
import com.ruoyi.knowledge.personalstudent.PersonalStudentModels.Values;
import java.util.List;
import org.apache.ibatis.annotations.Param;

public interface PersonalStudentMapper {
    List<Row> list(@Param("owner") long owner, @Param("q") String keyword, @Param("archived") boolean archived);

    Row find(@Param("owner") long owner, @Param("id") long id);

    Row lock(@Param("owner") long owner, @Param("id") long id);

    void insert(@Param("owner") long owner, @Param("student") Values student);

    int update(@Param("owner") long owner, @Param("id") long id, @Param("version") long version,
            @Param("student") Values student);

    int archive(@Param("owner") long owner, @Param("id") long id, @Param("version") long version,
            @Param("archived") boolean archived);
}
