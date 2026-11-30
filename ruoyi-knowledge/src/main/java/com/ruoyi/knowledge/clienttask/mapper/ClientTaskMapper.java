package com.ruoyi.knowledge.clienttask.mapper;

import com.ruoyi.knowledge.clienttask.ClientTaskRows;

import java.util.List;
import org.apache.ibatis.annotations.Param;

public interface ClientTaskMapper {
    ClientTaskRows.Submission submissionByKey(@Param("owner") String owner, @Param("key") String key);
    ClientTaskRows.Submission submission(String id);
    ClientTaskRows.Work work(String id);
    ClientTaskRows.Work lockWork(String id);
    void insertWork(ClientTaskRows.Work row);
    void insertSubmission(ClientTaskRows.Submission row);
    void insertInputAsset(@Param("submissionId") String submissionId, @Param("assetId") long assetId, @Param("seq") int seq);
    void insertExecution(ClientTaskRows.Execution row);
    int reviseWork(@Param("id") String id, @Param("submissionId") String submissionId,
            @Param("executionId") String executionId, @Param("revision") int revision,
            @Param("title") String title, @Param("now") long now);
    long countWorks(String owner);
    List<ClientTaskRows.Work> works(@Param("owner") String owner, @Param("offset") long offset, @Param("limit") int limit);
    ClientTaskRows.Execution execution(String id);
    ClientTaskRows.Execution executionBySubmission(String submissionId);
    ClientTaskRows.Execution lockExecution(String id);
    ClientTaskRows.Execution running(@Param("owner") String owner, @Param("executor") String executor, @Param("modes") List<String> modes);
    ClientTaskRows.Execution queued(@Param("owner") String owner, @Param("modes") List<String> modes);
    int claim(@Param("id") String id, @Param("executor") String executor,
            @Param("tokenHash") String tokenHash, @Param("until") long until, @Param("now") long now);
    int heartbeat(@Param("id") String id, @Param("until") long until, @Param("now") long now);
    void applyExecution(@Param("id") String id, @Param("state") String state,
            @Param("sequence") long sequence, @Param("now") long now);
    void supersede(String id);
    int applyWork(@Param("id") String id, @Param("executionId") String executionId,
            @Param("state") String state, @Param("message") String message, @Param("now") long now);
    ClientTaskRows.EventRow event(@Param("executionId") String executionId, @Param("epoch") long epoch, @Param("eventKey") String key);
    ClientTaskRows.EventRow eventBySequence(@Param("executionId") String executionId, @Param("epoch") long epoch, @Param("sequence") long sequence);
    void insertEvent(ClientTaskRows.EventRow row);
    void insertResult(ClientTaskRows.Result row);
    void insertFile(ClientTaskRows.FileRow row);
    void insertKnowledgeRef(@Param("id") String id, @Param("resultSetId") String resultSetId, @Param("questionId") Long questionId, @Param("sourceId") Long sourceId);
    List<ClientTaskRows.Result> results(String workOrderId);
    List<ClientTaskRows.FileRow> files(@Param("resultIds") List<String> resultIds);
    ClientTaskRows.FileRow resultFile(@Param("workOrderId") String workOrderId, @Param("fileId") String fileId);
    List<ClientTaskRows.Asset> assets(@Param("ids") List<Long> ids);
    List<ClientTaskRows.ProductQuestion> productQuestions(@Param("ids") List<Long> ids);
    List<ClientTaskRows.Product> products(@Param("ids") List<Long> ids);
    List<ClientTaskRows.KnowledgeRef> questions(@Param("ids") List<Long> ids);
    List<ClientTaskRows.KnowledgeRef> sources(@Param("ids") List<Long> ids);
}
