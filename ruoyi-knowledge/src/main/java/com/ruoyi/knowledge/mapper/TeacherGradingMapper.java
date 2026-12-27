package com.ruoyi.knowledge.mapper;

import com.ruoyi.knowledge.teachergrading.GradingJournal.Child;
import com.ruoyi.knowledge.teachergrading.GradingJournal.Event;
import com.ruoyi.knowledge.teachergrading.GradingJournal.Header;
import com.ruoyi.knowledge.teachergrading.GradingJournal.Question;
import com.ruoyi.knowledge.teachergrading.GradingJournal.Receipt;
import com.ruoyi.knowledge.teachergrading.GradingJournal.Response;
import com.ruoyi.knowledge.teachergrading.GradingJournal.ResponseKey;
import com.ruoyi.knowledge.teachergrading.GradingJournal.Stats;
import com.ruoyi.knowledge.teachergrading.GradingJournal.Write;
import com.ruoyi.knowledge.teachergrading.TeacherGradingModels.Reason;
import java.util.List;
import org.apache.ibatis.annotations.Param;

public interface TeacherGradingMapper {
    Long lockOwner(@Param("owner") long owner);

    List<Header> list(@Param("owner") long owner, @Param("student") Long student, @Param("source") String source);

    Header header(@Param("owner") long owner, @Param("id") long id);

    List<Stats> totals(@Param("owner") long owner, @Param("ids") List<Long> ids, @Param("version") Integer version);

    Stats summary(@Param("owner") long owner, @Param("student") long student);

    List<Reason> reasons(@Param("owner") long owner, @Param("student") long student);

    List<Response> responses(@Param("owner") long owner, @Param("id") long id, @Param("version") int version);

    List<Child> children(@Param("owner") long owner, @Param("id") long id, @Param("version") int version);

    Receipt byEvent(@Param("owner") long owner, @Param("key") String key);

    Receipt bySource(@Param("owner") long owner, @Param("student") long student, @Param("source") String source);

    List<Question> publicQuestions(@Param("ids") List<Long> ids, @Param("approvalJson") String approvalJson);

    int appendEvent(@Param("owner") long owner, @Param("event") Event event);

    int advance(@Param("owner") long owner, @Param("student") long student, @Param("id") long id,
            @Param("expected") int expected);

    int appendResponses(@Param("owner") long owner, @Param("record") long record, @Param("version") int version,
            @Param("event") Event event, @Param("rows") List<Write> rows);

    List<ResponseKey> keys(@Param("owner") long owner, @Param("record") long record, @Param("version") int version);

    int appendChildren(@Param("owner") long owner, @Param("student") long student, @Param("record") long record,
            @Param("version") int version, @Param("rows") List<Child> rows);
}
