package com.ruoyi.knowledge.clienttask;

import com.ruoyi.knowledge.clienttask.mapper.ClientTaskMapper;

import com.alibaba.fastjson2.JSON;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.springframework.stereotype.Service;
import static com.ruoyi.knowledge.clienttask.ClientTaskSupport.check;
import static com.ruoyi.knowledge.clienttask.ClientTaskSupport.id;
import static com.ruoyi.knowledge.clienttask.ClientTaskSupport.numeric;
import static com.ruoyi.knowledge.clienttask.ClientTaskSupport.canonical;
import static com.ruoyi.knowledge.clienttask.ClientTaskSupport.config;

/** Accepts stable knowledge-library references, never arbitrary output URLs or success flags. */
@Service
public class ClientTaskResultService {
    private final ClientTaskMapper mapper;
    private final com.ruoyi.knowledge.review.KbReviewService reviews;
    private final com.ruoyi.knowledge.productlibrary.ProductLibraryRegistrar library;
    public ClientTaskResultService(ClientTaskMapper mapper, com.ruoyi.knowledge.review.KbReviewService reviews,
            com.ruoyi.knowledge.productlibrary.ProductLibraryRegistrar library) {
        this.mapper = mapper; this.reviews = reviews; this.library = library;
    }
    public String save(ClientTaskRows.Work work, ClientTaskRows.Execution execution,
            ClientTaskModels.Completion completion, String worker) {
        check(completion != null, "完成回传缺少知识库回执", 400);
        var questionIds = numbers(completion.questionIds()); var sourceIds = numbers(completion.sourceIds());
        check(!questionIds.isEmpty(), "完成回传必须包含真实已入库或复用题目", 400);
        var questions = mapper.questions(questionIds);
        check(questions.size() == questionIds.size(), "回传题目不存在", 409);
        if (!sourceIds.isEmpty()) { check(mapper.sources(sourceIds).size() == sourceIds.size(), "回传来源不存在", 409); }
        var config = config(mapper.submission(execution.submissionId).configJson);
        check(questions.stream().allMatch(q -> config.subject().equals(q.subject)), "回传题目学科与任务要求不一致", 409);
        if (!config.mode().equals("INTAKE")) { reviews.assertUsable(questionIds); }
        var outputs = completion.files() == null ? List.<ClientTaskModels.OutputFile>of() : completion.files();
        validateBundle(config, completion.exerciseCount(), questionIds.size(), outputs);
        var files = resolveFiles(outputs, work.ownerUsername, worker, questionIds);
        if (!outputs.isEmpty()) {
            library.registerCompleted(outputs.stream().map(o -> numeric(o.productId())).toList());
        }
        var result = new ClientTaskRows.Result(); result.id = id(); result.workOrderId = work.id;
        result.submissionId = execution.submissionId; result.executionId = execution.id; result.resultVersion = work.revision;
        result.summaryJson = JSON.toJSONString(new ClientTaskModels.ResultSummary(completion.message(), questionIds.size(), sourceIds.size()));
        result.knowledgeReceiptJson = canonical(completion); result.createdAt = System.currentTimeMillis(); mapper.insertResult(result);
        for (long value : questionIds) { mapper.insertKnowledgeRef(id(), result.id, value, null); }
        for (long value : sourceIds) { mapper.insertKnowledgeRef(id(), result.id, null, value); }
        for (var file : files) { file.id = id(); file.resultSetId = result.id; mapper.insertFile(file); }
        return result.id;
    }
    private void validateBundle(ClientTaskModels.Config config, Integer exercises, int questionCount,
            List<ClientTaskModels.OutputFile> files) {
        if (config.mode().equals("INTAKE")) { check(files.isEmpty(), "题目录入只返回入库摘要", 400); return; }
        int expectedExercises = config.mode().equals("PRACTICE") ? config.modeOptions().copyCount() : 1;
        check(exercises != null && exercises == expectedExercises, "整册实际练习组数与配置不一致", 409);
        if (config.mode().equals("PRACTICE")) {
            check(questionCount == expectedExercises * config.modeOptions().questionsPerCopy(), "整册实际题量与配置不一致", 409);
        }
        Set<String> roles = new HashSet<>();
        for (var file : files) {
            check(roles.add(role(file.role())), "整册同角色不能重复文件", 400);
            check(file.copyIndex() == 1 && "BUNDLE".equals(file.sheetId()), "本轮结果应为整册文件", 400);
        }
        check(roles.equals(config.includeAnswer() ? Set.of("STUDENT", "TEACHER") : Set.of("STUDENT")), "整册须有学生版及按配置需要的教师版", 409);
    }
    private List<ClientTaskRows.FileRow> resolveFiles(List<ClientTaskModels.OutputFile> outputs, String owner,
            String worker, List<Long> questionIds) {
        if (outputs.isEmpty()) { return List.of(); }
        var productIds = outputs.stream().map(o -> numeric(o.productId())).toList();
        check(new HashSet<>(productIds).size() == productIds.size(), "学生与教师不能复用同一成品记录", 400);
        var products = mapper.products(productIds);
        check(products.size() == productIds.size(), "成品或成品档案不存在", 409);
        var assets = mapper.assets(products.stream().map(p -> p.assetId).distinct().toList());
        var links = mapper.productQuestions(productIds);
        var rows = new ArrayList<ClientTaskRows.FileRow>();
        for (var output : outputs) {
            var product = products.stream().filter(p -> p.id == numeric(output.productId())).findFirst().orElseThrow();
            check(owner.equals(product.createBy) || worker.equals(product.createBy), "成品不在本次允许归属范围", 403);
            var linked = links.stream().filter(ref -> ref.productId == product.id).map(ref -> ref.questionId).collect(java.util.stream.Collectors.toSet());
            check(linked.equals(new HashSet<>(questionIds)), "成品题单与本次知识库回执不一致", 409);
            check("STUDENT".equals(role(output.role())) ? "STUDENT".equals(product.audienceRole)
                    : Set.of("INLINE_ANSWER", "SEPARATE_ANSWER", "TEACHER").contains(product.audienceRole), "成品使用角色不匹配", 409);
            var asset = assets.stream().filter(a -> a.assetId == product.assetId).findFirst().orElse(null);
            check(asset != null && "READY".equals(asset.status) && "application/pdf".equals(asset.contentType), "成品PDF资产未就绪", 409);
            var row = new ClientTaskRows.FileRow(); row.sheetId = "BUNDLE"; row.copyIndex = 1; row.role = role(output.role());
            row.productId = product.id; row.assetId = product.assetId; row.fileName = asset.originalName;
            row.contentType = asset.contentType; row.sha256 = asset.sha256; row.fileSize = asset.fileSize; row.pageCount = output.pageCount(); rows.add(row);
        }
        check(rows.size() < 2 || !Objects.equals(rows.get(0).sha256, rows.get(1).sha256), "学生和教师文件内容不能相同", 409);
        return rows;
    }
    private static String role(String value) { return "ANSWER".equals(value) ? "TEACHER" : value; }
    private static List<Long> numbers(List<String> values) {
        check(values != null, "缺少知识库引用数组", 400);
        var ids = values.stream().map(ClientTaskSupport::numeric).toList();
        check(new HashSet<>(ids).size() == ids.size(), "知识库引用不能重复", 400); return ids;
    }
}
