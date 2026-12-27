package com.ruoyi.knowledge.teachergrading;

import com.github.pagehelper.PageHelper;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.mapper.TeacherGradingSourceMapper;
import com.ruoyi.knowledge.taskcenter.TaskCenterAccess;
import com.ruoyi.knowledge.teachergrading.TeacherGradingSourceModels.Source;
import com.ruoyi.knowledge.teachergrading.TeacherGradingSourceModels.SourcePage;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TeacherGradingSources {
    public static final String PERMISSION =
            "@ss.hasPermi('knowledge:question:list') and @ss.hasPermi('knowledge:client:query')";
    private final TeacherGradingSourceMapper mapper;
    private final ObjectProvider<TaskCenterAccess> access;

    public TeacherGradingSources(TeacherGradingSourceMapper mapper, ObjectProvider<TaskCenterAccess> access) {
        this.mapper = mapper;
        this.access = access;
    }

    @Transactional(readOnly = true)
    public SourcePage list(int pageNum, int pageSize) {
        if (pageNum < 1 || pageSize < 1 || pageSize > 100) {
            throw new ServiceException("页码从 1 开始，每页 1 至 100 条", 400);
        }
        String owner = owner();
        var page = PageHelper.startPage(pageNum, pageSize).setReasonable(false);
        try {
            List<Source> rows = mapper.list(owner);
            return new SourcePage(rows, page.getTotal(), 200, "查询成功");
        } finally {
            PageHelper.clearPage();
        }
    }

    // Manual records do not require task permissions. A task-backed save must independently
    // enforce them even when the source picker was never opened by the current user.
    @PreAuthorize(PERMISSION)
    @Transactional
    public void requireConfirmed(String taskId, String resultId, Integer resultVersion, String manifestHash) {
        if (!validId(taskId) || !validId(resultId) || resultVersion == null || resultVersion <= 0
                || manifestHash == null || !manifestHash.matches("[a-f0-9]{64}")) {
            throw new ServiceException("批改来源标识、版本或清单摘要无效", 400);
        }
        Source source = mapper.lockConfirmed(owner(), taskId);
        if (source == null || !taskId.equals(source.taskId())) {
            throw new ServiceException("未找到本人已确认的批改任务", 404);
        }
        if (!resultId.equals(source.resultId()) || resultVersion != source.resultVersion()
                || !manifestHash.equals(source.manifestHash())) {
            throw new ServiceException("批改结果已变化，请重新选择已确认的版本", 409);
        }
    }

    private static boolean validId(String value) {
        return value != null && value.matches("[A-Za-z0-9._-]{1,64}");
    }

    private String owner() {
        TaskCenterAccess taskCenter = access.getIfAvailable();
        if (taskCenter == null) {
            throw new ServiceException("任务中心未启用，暂不能引用批改结果", 503);
        }
        return taskCenter.ownerId();
    }
}
