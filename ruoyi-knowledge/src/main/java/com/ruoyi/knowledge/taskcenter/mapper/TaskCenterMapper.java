package com.ruoyi.knowledge.taskcenter.mapper;

import com.ruoyi.knowledge.taskcenter.TaskCenterModels;
import com.ruoyi.knowledge.taskcenter.TaskCenterRows;
import java.util.List;
import org.apache.ibatis.annotations.Param;

/** P0 SQL fact boundary; no business service embeds SQL. */
public interface TaskCenterMapper {
    TaskCenterRows.Work work(String id);
    TaskCenterRows.Work lockWork(String id);
    void insertWork(TaskCenterRows.Work row);
    int updateWork(TaskCenterRows.Work row);
    TaskCenterRows.Submission submission(String id);
    TaskCenterRows.Submission submissionKey(@Param("owner") String owner, @Param("key") String key);
    void insertSubmission(TaskCenterRows.Submission row);
    void insertInput(@Param("submission") String submission, @Param("asset") long asset, @Param("seq") int seq);
    TaskCenterRows.Execution execution(String id);
    TaskCenterRows.Execution lockExecution(String id);
    void insertExecution(TaskCenterRows.Execution row);
    void updateExecution(TaskCenterRows.Execution row);
    int maxAttempt(String taskId);
    List<TaskCenterRows.Execution> pendingExecutions(@Param("ownerUsername") String ownerUsername,
            @Param("capabilities") List<TaskCenterModels.Capability> capabilities,
            @Param("productionCapabilities") List<TaskCenterModels.ProductionCapability> productionCapabilities,
            @Param("referenceResources") boolean referenceResources, @Param("exactTaskId") String exactTaskId,
            @Param("exactSubmissionId") String exactSubmissionId);
    TaskCenterRows.Execution inFlightExecution(String executor);
    TaskCenterRows.Result result(String id);
    long countExecutionResults(String executionId);
    long countQueuedContinuationForRetry(@Param("task") String taskId, @Param("submission") String submissionId);
    void insertResult(TaskCenterRows.Result row);
    void insertFile(TaskCenterRows.FileRow row);
    void linkAnswer(@Param("id") String id, @Param("answer") String answer);
    TaskCenterRows.FileRow file(@Param("taskId") String taskId, @Param("fileId") String fileId);
    long countResults(String taskId);
    List<TaskCenterRows.Result> results(@Param("id") String id, @Param("offset") long offset, @Param("limit") int limit);
    TaskCenterRows.Event event(@Param("execution") String execution, @Param("epoch") long epoch, @Param("key") String key);
    TaskCenterRows.Event eventByKey(@Param("execution") String execution, @Param("key") String key);
    void insertEvent(TaskCenterRows.Event row);
    TaskCenterRows.Action action(@Param("task") String task, @Param("actorKind") String actorKind,
            @Param("actor") String actor, @Param("key") String key);
    TaskCenterRows.Action actionById(String id);
    TaskCenterRows.Action queuedContinuation(String taskId);
    TaskCenterRows.Action waitingContinuation(String taskId);
    TaskCenterRows.Action currentInputRequest(@Param("task") String taskId, @Param("execution") String executionId);
    TaskCenterRows.Event latestCheckpoint(@Param("execution") String executionId, @Param("epoch") long epoch);
    List<TaskCenterRows.Action> queuedContinuations(@Param("ids") List<String> taskIds);
    long countRounds(String taskId);
    List<TaskCenterRows.Round> rounds(@Param("id") String id, @Param("offset") long offset, @Param("limit") int limit);
    int historyScope(@Param("task") String taskId, @Param("ancestor") String ancestorId);
    void insertAction(TaskCenterRows.Action row);
    long countActions(String taskId);
    List<TaskCenterRows.Action> actions(@Param("id") String id, @Param("offset") long offset, @Param("limit") int limit);
    long countWorkspaceThreads(TaskCenterRows.WorkspaceQuery query);
    List<TaskCenterRows.WorkspaceRow> workspaceThreads(TaskCenterRows.WorkspaceQuery query);
    long countWorkspaceRounds(TaskCenterRows.WorkspaceQuery query);
    List<TaskCenterRows.Round> workspaceRounds(TaskCenterRows.WorkspaceQuery query);
    long countWorks(TaskCenterRows.Query query);
    List<TaskCenterRows.Work> works(TaskCenterRows.Query query);
    TaskCenterRows.Draft draft(String id);
    TaskCenterRows.Draft lockDraft(String id);
    TaskCenterRows.Draft draftKey(@Param("owner") String owner, @Param("key") String key);
    void insertDraft(TaskCenterRows.Draft row);
    void updateDraft(TaskCenterRows.Draft row);
    List<TaskCenterRows.Draft> pendingDrafts(String ownerUsername);
    TaskCenterRows.Draft inFlightDraft(String executor);
    String ownerUsername(String ownerUserId);
    List<TaskCenterRows.Asset> assets(@Param("ids") List<Long> ids);
    List<TaskCenterRows.Product> products(@Param("ids") List<Long> ids);
    long countQuestion(@Param("ids") List<Long> ids);
    long countSource(@Param("ids") List<Long> ids);
    void insertKnowledge(@Param("id") String id, @Param("result") String result,
            @Param("question") Long question, @Param("source") Long source);
}
