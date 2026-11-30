package com.ruoyi.knowledge.taskcenter;

import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.knowledge.taskcenter.mapper.TaskCenterMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.array;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.check;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.object;

/** Bounded immutable round history; a bound worker may read only its task and ancestor records. */
@Service
@ConditionalOnProperty(prefix="knowledge.task-center", name="enabled", havingValue="true")
public class TaskCenterHistoryService {
    private final TaskCenterMapper mapper;
    private final TaskCenterAccess access;
    public TaskCenterHistoryService(TaskCenterMapper mapper, TaskCenterAccess access) { this.mapper=mapper; this.access=access; }
    private TaskCenterRows.Work scope(String id, String executorId, String executionId) {
        var task=mapper.work(id); check(task != null, "历史任务不存在",404);
        if (executorId == null && executionId == null) { access.own(task); return task; }
        check(executorId != null && executionId != null,"缺少历史读取的执行作用域",400); access.worker(executorId);
        var execution=mapper.execution(executionId); check(execution != null && executorId.equals(execution.executorId),"执行作用域不属于该Mac",403);
        var assigned=mapper.work(execution.workOrderId);
        check(TaskCenterAccess.permitsWorkerExecution(access, assigned, execution) && assigned.ownerUserId.equals(task.ownerUserId)
                && mapper.historyScope(assigned.id,id)>0,"历史记录不在当前任务或祖先范围",403);
        check(execution.id.equals(assigned.currentExecutionId) && "RUNNING".equals(execution.state)
                && "RUNNING".equals(assigned.lifecycleState), "历史读取的执行已封口", 409);
        check(execution.leaseUntil > System.currentTimeMillis(), "历史读取租约已过期", 410);
        return task;
    }
    public TaskCenterModels.RoundPage rounds(String id,int page,int size,String executorId,String executionId) {
        TaskCenterTaskService.page(page,size); var task=scope(id,executorId,executionId); long total=mapper.countRounds(id);
        var rows=mapper.rounds(id,(long)(page-1)*size,size).stream().map(TaskCenterHistoryService::round).toList();
        return new TaskCenterModels.RoundPage(id,task.parentTaskId,task.relationType,rows,total,page,size);
    }
    static TaskCenterModels.RoundView round(TaskCenterRows.Round row) {
        var basis=row.basedOnResultId == null ? null : JSONObject.of("resultId",row.basedOnResultId,"resultVersion",row.basisResultVersion,"manifestHash",row.basisManifestHash);
        var envelope=JSONObject.of("spec",object(row.configJson),"feedbackSnapshot",array(row.feedbackSnapshotJson),"basedOnResult",basis);
        var result=row.resultId == null ? null : new TaskCenterModels.ResultView(row.resultId,row.resultVersion,row.manifestHash,object(row.manifestJson),row.executionId,row.resultCreatedAt);
        return new TaskCenterModels.RoundView(row.revision,row.id,row.inputHash,envelope,row.executionId,row.attemptNo,row.executionState,result,row.createdAt);
    }
    public TaskCenterRows.FileRow file(String id,String fileId,String executorId,String executionId) {
        scope(id,executorId,executionId); var file=mapper.file(id,fileId); check(file != null,"文件不属于历史任务",404); return file;
    }
}
