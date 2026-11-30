package com.ruoyi.knowledge.taskcenter;

import com.ruoyi.knowledge.taskcenter.mapper.TaskCenterMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.check;

/** Bounded database projections over existing tasks and drafts; no shadow thread table. */
@Service
@ConditionalOnProperty(prefix="knowledge.task-center", name="enabled", havingValue="true")
public class TaskCenterWorkspaceService {
    private final TaskCenterMapper mapper;
    private final TaskCenterAccess access;

    public TaskCenterWorkspaceService(TaskCenterMapper mapper, TaskCenterAccess access) {
        this.mapper = mapper;
        this.access = access;
    }

    public TaskCenterModels.WorkspaceThreadPage threads(int page, int size, String keyword, String state) {
        TaskCenterTaskService.page(page, size);
        check(keyword == null || keyword.length() <= 80, "工作台搜索最多80字", 400);
        var query = new TaskCenterRows.WorkspaceQuery(access.ownerId(), null, keyword, state, (long) (page - 1) * size, size);
        long total = mapper.countWorkspaceThreads(query);
        var rows = mapper.workspaceThreads(query).stream().map(row -> new TaskCenterModels.WorkspaceThread(
                row.threadKey, row.rootTaskId, row.activeDraftId, row.currentTaskId, row.title,
                row.taskType, row.state, row.updatedAt, row.diagnostic)).toList();
        return new TaskCenterModels.WorkspaceThreadPage(rows, total, page, size);
    }

    /** A direct link to any owned task in the thread reads the same normalized round history. */
    public TaskCenterModels.WorkspaceRoundPage rounds(String memberTaskId, int page, int size) {
        TaskCenterTaskService.page(page, size);
        var task = mapper.work(memberTaskId);
        access.own(task);
        check("task-center/v1".equals(task.protocolVersion), "历史任务不在工作台协议内", 404);
        var query = new TaskCenterRows.WorkspaceQuery(access.ownerId(), memberTaskId, null, null, (long) (page - 1) * size, size);
        long total = mapper.countWorkspaceRounds(query);
        var rows = mapper.workspaceRounds(query).stream().map(row -> {
            var detail = TaskCenterHistoryService.round(row);
            return new TaskCenterModels.WorkspaceRound(row.workOrderId, row.parentTaskId, row.relationType, detail.revision(),
                    detail.submissionId(), detail.inputHash(), detail.inputEnvelope(), detail.executionId(),
                    detail.attemptNo(), detail.executionState(), detail.result(), detail.createdAt());
        }).toList();
        return new TaskCenterModels.WorkspaceRoundPage(rows, total, page, size);
    }
}
