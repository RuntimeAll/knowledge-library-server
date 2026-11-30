package com.ruoyi.knowledge.taskcenter;

import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.common.utils.SecurityUtils;
import com.ruoyi.knowledge.layout.IKbRenderService;
import com.ruoyi.knowledge.productlibrary.ProductLibraryQueryService;
import com.ruoyi.knowledge.taskcenter.TaskCenterModels.*;
import com.ruoyi.knowledge.taskcenter.mapper.TaskCenterMapper;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Service;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.*;

@Service
public class TaskCenterProductReference {
    private final ProductLibraryQueryService library;
    private final IKbRenderService renders;
    private final TaskCenterMapper mapper;

    public TaskCenterProductReference(ProductLibraryQueryService library, IKbRenderService renders, TaskCenterMapper mapper) {
        this.library = library;
        this.renders = renders;
        this.mapper = mapper;
    }

    public JSONObject snapshot(ProductRef selected, OriginResult origin, String ownerId) {
        check(selected != null && selected.workId() != null && selected.versionId() != null, "请选择准确成品版本", 400);
        check(SecurityUtils.hasPermi("knowledge:product:query") && SecurityUtils.hasPermi("knowledge:asset:download"),
                "没有成品参考读取权限", 403);
        var version = library.version(selected.workId(), selected.versionId());
        check(version.files().size() <= 100 && version.files().stream().filter(f -> "MAIN".equals(f.role())).count() == 1,
                "准确成品版本的配套不完整", 409);
        var main = version.files().stream().filter(f -> "MAIN".equals(f.role())).findFirst().orElseThrow();
        var files = version.files().stream().map(file -> {
            check(file.available() && file.sha256() != null && file.sha256().matches("[a-f0-9]{64}")
                    && file.contentType() != null && file.size() > 0, "成品参考文件不可用", 409);
            check(!List.of("ANSWER_INLINE", "ANSWER_ONLY").contains(file.role()) || main.id().equals(file.answerForId()),
                    "历史答案配套不属于所选主成品", 409);
            renders.assertAssetDownload(number(file.assetId()));
            return new ReferenceFile("product-" + hash(List.of(selected.versionId(), file.id())).substring(0, 32),
                    "PRODUCT_VERSION", file.assetId(), file.id(), file.fileName(), file.contentType(), file.size(), file.sha256());
        }).toList();
        if (origin != null) { exactOrigin(selected, origin, ownerId); }
        return JSONObject.of("workId", selected.workId(), "versionId", selected.versionId(),
                "versionNo", version.versionNo(), "originResult", origin, "members", version.files(), "referenceFiles", files);
    }

    TaskCenterRows.Result exactOrigin(ProductRef selected, OriginResult origin, String ownerId) {
        var task = mapper.work(origin.taskId());
        check(task != null && ownerId.equals(task.ownerUserId), "所选制作来源不属于本人", 403);
        var result = mapper.result(origin.resultId());
        check(result != null && task.id.equals(result.workOrderId) && result.resultVersion == origin.resultVersion()
                && Objects.equals(result.manifestHash, origin.manifestHash()) && selected.workId().equals(result.productWorkId)
                && selected.versionId().equals(result.productVersionId), "制作来源与所选准确版本不一致", 409);
        return result;
    }

    static JSONObject contextRecord(String action, int revision, JSONObject snapshot) {
        var value = JSONObject.of("kind", "PRODUCT_REFERENCE", "schemaVersion", "draft-product-reference/v1",
                "action", action, "draftRevision", revision, "snapshot", snapshot);
        value.put("contextHash", hash(value));
        return value;
    }

    static JSONObject current(TaskCenterRows.Draft draft) {
        var entries = array(draft.messagesJson);
        for (int i = entries.size() - 1; i >= 0; i--) {
            var item = entries.getJSONObject(i);
            if (item != null && "PRODUCT_REFERENCE".equals(item.getString("kind"))) {
                var checkable = new JSONObject(item);
                var expected = checkable.remove("contextHash");
                check(hash(checkable).equals(expected), "草稿成品参考无法核对", 409);
                return item;
            }
        }
        return null;
    }

    static boolean selected(JSONObject context) {
        return context != null && "SET".equals(context.getString("action")) && context.getJSONObject("snapshot") != null;
    }

    static JSONObject editableSpec(TaskCenterModels.Spec spec, JSONObject snapshot) {
        var value = new JSONObject(spec.raw());
        value.put("referenceProduct", JSONObject.of("workId", snapshot.getString("workId"), "versionId", snapshot.getString("versionId")));
        value.put("referenceProductSnapshot", snapshot);
        return value;
    }
}
