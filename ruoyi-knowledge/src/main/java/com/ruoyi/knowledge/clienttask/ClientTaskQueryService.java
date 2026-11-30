package com.ruoyi.knowledge.clienttask;

import com.ruoyi.knowledge.clienttask.mapper.ClientTaskMapper;

import com.alibaba.fastjson2.JSON;
import com.ruoyi.common.utils.SecurityUtils;
import java.util.List;
import org.springframework.stereotype.Service;
import static com.ruoyi.knowledge.clienttask.ClientTaskSupport.check;
import static com.ruoyi.knowledge.clienttask.ClientTaskSupport.config;

/** Bounded owner-filtered SQL pages and a phone-safe read model. */
@Service
public class ClientTaskQueryService {
    private final ClientTaskMapper mapper;
    public ClientTaskQueryService(ClientTaskMapper mapper) { this.mapper = mapper; }
    public ClientTaskModels.Page list(int page, int size) {
        check(page >= 1 && size >= 1 && size <= 100, "分页须为正数且每页不超过100", 400);
        String owner = String.valueOf(SecurityUtils.getUserId());
        return new ClientTaskModels.Page(mapper.works(owner, (long) (page - 1) * size, size).stream()
                .map(ClientTaskQueryService::summary).toList(), mapper.countWorks(owner), page, size);
    }
    public ClientTaskModels.TaskDetail detail(String id) {
        var work = owned(id); var input = mapper.submission(work.currentSubmissionId);
        var results = mapper.results(id);
        var files = results.isEmpty() ? List.<ClientTaskRows.FileRow>of() : mapper.files(results.stream().map(r -> r.id).toList());
        var views = results.stream().map(r -> new ClientTaskModels.ResultView(r.id, r.submissionId, r.resultVersion,
                "READY", JSON.parseObject(r.summaryJson, ClientTaskModels.ResultSummary.class),
                files.stream().filter(f -> f.resultSetId.equals(r.id)).map(ClientTaskQueryService::fileView).toList())).toList();
        return new ClientTaskModels.TaskDetail(work.id, work.displayTitle, work.taskType, work.state,
                String.valueOf(work.rowVersion), work.revision, input.id, work.createdAt, work.updatedAt,
                (JSON.parseObject(input.configJson).containsKey("taskType") ? com.ruoyi.knowledge.taskcenter.TaskCenterLegacyAdapter.config(JSON.parseObject(input.configJson)) : config(input.configJson)), work.stageMessage, views);
    }
    public ClientTaskRows.FileRow file(String id, String fileId) {
        owned(id); var result = mapper.resultFile(id, fileId);
        check(result != null, "文件不属于此任务", 404); return result;
    }
    private ClientTaskRows.Work owned(String id) {
        var work = mapper.work(id);
        check(work != null && String.valueOf(SecurityUtils.getUserId()).equals(work.ownerUserId), "制作记录不存在或无权", 403);
        return work;
    }
    private static ClientTaskModels.TaskSummary summary(ClientTaskRows.Work w) {
        return new ClientTaskModels.TaskSummary(w.id, w.displayTitle, w.taskType, w.state,
                String.valueOf(w.rowVersion), w.revision, w.currentSubmissionId, w.createdAt, w.updatedAt);
    }
    private static ClientTaskModels.FileView fileView(ClientTaskRows.FileRow f) {
        return new ClientTaskModels.FileView(f.id, f.sheetId, f.copyIndex, f.role, f.fileName, f.contentType,
                f.fileSize, f.sha256, f.pageCount, true);
    }
}
