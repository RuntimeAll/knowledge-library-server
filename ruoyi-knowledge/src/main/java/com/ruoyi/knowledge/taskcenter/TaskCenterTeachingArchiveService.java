package com.ruoyi.knowledge.taskcenter;

import com.ruoyi.knowledge.dto.KbAgentProductCompositionRequest;
import com.ruoyi.knowledge.dto.KbAgentProductCompositionRequest.FileInput;
import com.ruoyi.knowledge.productlibrary.AgentProductCompositionService;
import com.ruoyi.knowledge.productlibrary.ProductLibraryModels.VersionView;
import com.ruoyi.knowledge.productlibrary.mapper.ProductLibraryMapper;
import com.ruoyi.knowledge.review.KbQualityWrite;
import com.ruoyi.knowledge.taskcenter.mapper.TaskCenterMapper;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.check;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.number;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.object;

/** The formal worker can archive only its current owner-bound teaching composition. */
@Service
@ConditionalOnProperty(prefix = "knowledge.task-center", name = "enabled", havingValue = "true")
public class TaskCenterTeachingArchiveService {
    private static final Map<String, String> RESOURCE_TYPES = Map.of("PRACTICE", "SPECIAL_PRACTICE", "VARIANT", "VARIANT_PRACTICE");
    private static final Map<String, String> ROLES = Map.of("STUDENT", "MAIN", "TEACHER", "ANSWER_INLINE", "ANSWER", "ANSWER_ONLY");
    private static final Map<String, String> AUDIENCES = Map.of("STUDENT", "STUDENT", "TEACHER", "INLINE_ANSWER", "ANSWER", "ANSWER_ONLY");
    private static final Map<String, String> FORMATS = Map.of("PDF", "application/pdf", "HTML", "text/html");
    private final TaskCenterExecutionService executions;
    private final TaskCenterMapper mapper;
    private final ProductLibraryMapper library;
    private final AgentProductCompositionService compositions;

    public TaskCenterTeachingArchiveService(TaskCenterExecutionService executions, TaskCenterMapper mapper,
            ProductLibraryMapper library, AgentProductCompositionService compositions) {
        this.executions = executions;
        this.mapper = mapper;
        this.library = library;
        this.compositions = compositions;
    }

    @KbQualityWrite
    @Transactional
    public VersionView archive(String executionId, TaskCenterTeachingArchiveRequest request) {
        var work = executions.authorizeTeachingArchive(executionId, request);
        String type = RESOURCE_TYPES.get(work.taskType);
        check(type != null, "该归档入口只处理专项练习和举一反三", 403);
        var submission = mapper.submission(work.currentSubmissionId);
        check(submission != null && work.id.equals(submission.workOrderId) && work.ownerUserId.equals(submission.ownerUserId),
                "归档提交归属不符", 403);
        var spec = TaskCenterModels.Spec.fromJson(object(submission.configJson));
        String subject = spec.parameters() == null ? null : spec.parameters().getString("subject");
        check(work.taskType.equals(spec.taskType()) && ("MATH".equals(subject) || "SCIENCE".equals(subject))
                        && spec.raw().getJSONObject("productionCapabilityRef") != null,
                "归档须使用本轮已冻结的制作能力及学科", 409);
        check(!TaskCenterScienceVariant.enabled(work, spec.raw()) && !TaskCenterCompatibility.enabled(work, spec.raw()),
                "该制作方式的产物只保存在本人任务内", 403);
        // Historical acceptance payloads stay unchanged for same-key replay.
        boolean acceptance = TaskCenterOnlineAcceptance.OWNER.equals(work.ownerUsername);
        var prior = prior(work, submission);
        var files = prepareFiles(work, spec, executionId, request.files(), prior, acceptance);
        var composition = new KbAgentProductCompositionRequest("prd102-comp:" + executionId, subject, type,
                prior.workId(), prior.versionId(), (acceptance ? "工作台线上验收 · " : "工作台制作 · ") + work.id + "/" + submission.id,
                files, null);
        return compositions.archive(composition, work.ownerUsername);
    }

    private List<FileInput> prepareFiles(TaskCenterRows.Work work, TaskCenterModels.Spec spec, String executionId,
            List<TaskCenterTeachingArchiveRequest.FileInput> files, Prior prior, boolean acceptance) {
        var deliverables = spec.deliverables();
        check(files != null && !files.isEmpty() && files.size() <= 3
                        && deliverables != null && deliverables.size() == files.size(),
                "归档文件须完整覆盖本轮已确认的交付要求", 422);
        var fileIds = new HashSet<String>();
        var assetIds = new HashSet<Long>();
        var roles = new HashSet<String>();
        for (var file : files) {
            check(file != null && file.fileId() != null && file.fileId().matches("[A-Za-z0-9_-]{1,36}")
                            && fileIds.add(file.fileId()) && assetIds.add(number(file.assetId()))
                            && file.role() != null && ROLES.containsKey(file.role()) && roles.add(file.role()),
                    "归档文件标识、上传资产或角色重复或无效", 422);
        }
        var main = files.get(0);
        check("STUDENT".equals(main.role()) && main.answerForFileId() == null, "首项须是学生主文件", 422);
        Map<Long, TaskCenterRows.Asset> assets = mapper.assets(assetIds.stream().sorted().toList()).stream()
                .collect(Collectors.toMap(asset -> asset.assetId, Function.identity()));
        List<FileInput> output = new ArrayList<>();
        for (int index = 0; index < files.size(); index++) {
            var file = files.get(index);
            var deliverable = deliverables.get(index);
            var asset = assets.get(number(file.assetId()));
            check(asset != null && work.ownerUsername.equals(asset.createBy) && "READY".equals(asset.status)
                            && "PRODUCT_ORIGINAL".equals(asset.purpose)
                            && TaskCenterGradingAssets.externalKey(executionId, "file-" + file.fileId()).equals(asset.externalKey),
                    "归档仅可引用本任务本人且本执行上传的成品文件", 403);
            check(deliverable != null && file.role().equals(deliverable.role()) && deliverable.format() != null
                            && FORMATS.containsKey(deliverable.format()) && FORMATS.get(deliverable.format()).equals(asset.contentType)
                            && Objects.equals(file.sha256(), asset.sha256) && Objects.equals(file.size(), asset.fileSize)
                            && (index == 0 || main.fileId().equals(file.answerForFileId())),
                    "归档文件角色、配套、格式或字节事实不符", 422);
            String role = ROLES.get(file.role());
            String previous = prior.files().get(new FileSlot(role, asset.contentType));
            if (index == 0 && prior.workId() != null) {
                check(previous != null, "旧配套没有与本轮对应的主文件", 409);
            }
            output.add(new FileInput(file.assetId(), title(work, file.role(), acceptance), role, AUDIENCES.get(file.role()),
                    file.pageCount(), previous, file.sha256(), file.size()));
        }
        return output;
    }

    private Prior prior(TaskCenterRows.Work work, TaskCenterRows.Submission submission) {
        if (submission.basedOnResultId == null) { return Prior.empty(); }
        var result = mapper.result(submission.basedOnResultId);
        check(result != null && submission.basedOnResultId.equals(result.id), "本轮冻结的原结果不存在", 409);
        if (!work.id.equals(result.workOrderId) && !"CONTINUED".equals(work.relationType)) { return Prior.empty(); }
        var parent = mapper.work(result.workOrderId);
        check(parent != null && work.ownerUserId.equals(parent.ownerUserId) && work.ownerUsername.equals(parent.ownerUsername)
                        && work.taskType.equals(parent.taskType)
                        && mapper.historyScope(work.id, parent.id) > 0,
                "原结果不在本轮任务的真实续作范围", 403);
        check(result.productWorkId != null && result.productVersionId != null, "原结果缺少可续作的准确成品版本", 409);
        var version = library.version(result.productVersionId);
        check(version != null && result.productWorkId.equals(version.workId) && work.ownerUsername.equals(version.createBy)
                && "READY".equals(version.state), "原结果冻结的成品版本不可用", 409);
        Map<FileSlot, String> files = new HashMap<>();
        for (var member : library.members(List.of(version.id))) {
            check(files.putIfAbsent(new FileSlot(member.role, member.contentType), Long.toString(member.productId)) == null,
                    "原成品版角色不唯一，不能猜测对应的旧文件", 409);
        }
        return new Prior(result.productWorkId, result.productVersionId, Map.copyOf(files));
    }

    private static String title(TaskCenterRows.Work work, String role, boolean acceptance) {
        String suffix = switch (role) {
            case "TEACHER" -> "教师版";
            case "ANSWER" -> "答案";
            default -> "学生版";
        };
        return (acceptance ? "验收 · " : "") + work.displayTitle + " · " + suffix;
    }

    private record FileSlot(String role, String contentType) { }
    private record Prior(String workId, String versionId, Map<FileSlot, String> files) {
        static Prior empty() { return new Prior(null, null, Map.of()); }
    }
}
