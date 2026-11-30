package com.ruoyi.knowledge.productlibrary;

import static com.ruoyi.knowledge.productlibrary.ProductLibrarySupport.ROLES;
import static com.ruoyi.knowledge.productlibrary.ProductLibrarySupport.answer;
import static com.ruoyi.knowledge.productlibrary.ProductLibrarySupport.check;
import static com.ruoyi.knowledge.productlibrary.ProductLibrarySupport.hash;
import static com.ruoyi.knowledge.productlibrary.ProductLibrarySupport.id;
import static com.ruoyi.knowledge.productlibrary.ProductLibrarySupport.legacyAnswer;
import static com.ruoyi.knowledge.productlibrary.ProductLibrarySupport.numeric;
import static com.ruoyi.knowledge.productlibrary.ProductLibrarySupport.title;
import static com.ruoyi.knowledge.service.impl.KnowledgeRules.found;
import com.alibaba.fastjson2.JSON;
import com.ruoyi.common.utils.SecurityUtils;
import com.ruoyi.knowledge.productlibrary.mapper.ProductLibraryMapper;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Registers one complete deliverable composition atomically; never changes legacy files. */
@Service
public class ProductLibraryWriteService {
    private final ProductLibraryMapper mapper;
    private final ProductLibraryQueryService queries;
    public ProductLibraryWriteService(ProductLibraryMapper mapper, ProductLibraryQueryService queries) {
        this.mapper = mapper; this.queries = queries;
    }
    @Transactional
    public ProductLibraryModels.WorkDetail register(ProductLibraryModels.Register request) {
        return registerInternal(request, SecurityUtils.getUsername(), false);
    }
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    ProductLibraryModels.WorkDetail registerForComposition(ProductLibraryModels.Register request, String verifiedOwner) {
        return registerInternal(request, verifiedOwner, false);
    }

    @Transactional
    public ProductLibraryModels.WorkDetail registerAutomatic(ProductLibraryModels.Register request, String actor) {
        return registerInternal(request, actor == null ? "system" : actor, true);
    }
    private ProductLibraryModels.WorkDetail registerInternal(ProductLibraryModels.Register request, String actor, boolean automatic) {
        var files = validate(request);
        var main = files.stream().filter(f -> f.id == numeric(request.mainProductId())).findFirst().orElseThrow();
        var roots = java.util.stream.Stream.concat(files.stream().map(f -> f.rootProductId), files.stream().map(f -> f.id)).distinct().sorted().toList();
        check(mapper.lockRoots(roots).size() == roots.size(), "文件版本根记录缺失", 409);
        files = mapper.currentFiles(files.stream().map(f -> f.id).toList());
        validateReadyFiles(request, files);
        var work = mapper.lockWorkByRoot(main.rootProductId);
        if (request.workId() != null) {
            check(work != null && request.workId().equals(work.id), "题目文件不属于该主成品", 409);
        }
        String fingerprint = fingerprint(request);
        if (work == null) { work = createWork(main, actor); }
        work = found(mapper.lockWork(work.id));
        check(!"ATTACHED".equals(work.state), "该文件已归属另一主成品，不能重新作为独立主成品", 409);
        var old = mapper.versionByKey(work.id, request.operationKey());
        if (old != null) {
            check(fingerprint.equals(old.requestHash), "同一登记键不能用于不同配套", 409);
            return queries.registeredDetail(work.id);
        }
        if (!automatic && work.currentVersionId != null) {
            check(String.valueOf(work.rowVersion).equals(request.expectedRowVersion()), "主成品已变化，请刷新后保存", 409);
        }
        validateOwnership(work, request, files);
        if (automatic && wouldRegress(work, main, request)) { return queries.registeredDetail(work.id); }
        var version = makeVersion(work, request, fingerprint, actor);
        mapper.insertVersion(version);
        addMembers(version.id, request);
        check(mapper.activate(work.id, version.id, work.rowVersion, System.currentTimeMillis()) == 1, "主成品已变化", 409);
        return queries.registeredDetail(work.id);
    }
    private List<ProductLibraryRows.File> validate(ProductLibraryModels.Register request) {
        check(request != null && request.operationKey() != null && request.operationKey().matches("[A-Za-z0-9_.:-]{1,128}"), "登记键无效", 400);
        check(request.files() != null && !request.files().isEmpty() && request.files().size() <= 100, "须填写1至100个配套文件", 400);
        long mainId = numeric(request.mainProductId());
        var ids = request.files().stream().map(f -> numeric(f.productId())).toList();
        check(new HashSet<>(ids).size() == ids.size(), "配套文件不能重复", 400);
        check(request.files().stream().filter(f -> "MAIN".equals(f.role()) && numeric(f.productId()) == mainId).count() == 1
                && request.files().stream().filter(f -> "MAIN".equals(f.role())).count() == 1, "必须有且仅有对应题目主内容", 400);
        check(request.files().stream().allMatch(f -> ROLES.contains(f.role()) && (f.pageCount() == null || f.pageCount() > 0)), "内容类型或页数无效", 400);
        check(request.note() == null || request.note().length() <= 2000, "配套说明过长", 400);
        var files = mapper.files(ids); check(files.size() == ids.size(), "成品文件不存在", 409);
        validateReadyFiles(request, files);
        validateAnswers(request, ids);
        return files;
    }
    private void validateReadyFiles(ProductLibraryModels.Register request, List<ProductLibraryRows.File> files) {
        check(files.size() == request.files().size(), "成品文件不存在", 409);
        check(files.stream().allMatch(f -> "READY".equals(f.assetStatus) && !"RETIRED".equals(f.catalogStatus)), "配套文件尚未就绪", 409);
        var main = files.stream().filter(f -> f.id == numeric(request.mainProductId())).findFirst().orElseThrow();
        check(!legacyAnswer(main.audienceRole), "答案不能作为独立主成品，须归属题目", 400);
        check(files.stream().allMatch(f -> f.subject == null || main.subject == null || main.subject.equals(f.subject)), "题目与配套内容学科不一致", 409);
        for (var file : files) {
            var role = request.files().stream().filter(f -> numeric(f.productId()) == file.id).findFirst().orElseThrow().role();
            check(!legacyAnswer(file.audienceRole) || answer(role), "明确答案文件须作为附属答案登记", 400);
        }
    }
    private void validateAnswers(ProductLibraryModels.Register request, List<Long> ids) {
        var links = mapper.questions(ids).stream().collect(Collectors.groupingBy(q -> q.productId));
        var main = signature(links.getOrDefault(numeric(request.mainProductId()), List.of()));
        for (var file : request.files()) {
            if (!answer(file.role())) { continue; }
            var other = signature(links.getOrDefault(numeric(file.productId()), List.of()));
            if (!main.isEmpty() || !other.isEmpty()) {
                check(main.equals(other), "答案题单与题目主内容不一致", 409);
            } else {
                check(request.note() != null && !request.note().isBlank(), "无冻结题单的答案配套须填写核对依据", 400);
            }
        }
    }
    private void validateOwnership(ProductLibraryRows.Work work, ProductLibraryModels.Register request, List<ProductLibraryRows.File> files) {
        var ids = files.stream().map(f -> f.id).toList();
        var bindings = mapper.bindings(ids);
        check(bindings.stream().noneMatch(v -> v.productId == numeric(request.mainProductId()) && answer(v.role)),
                "该文件已作为附属答案，不能创建独立主成品", 409);
        for (var input : request.files()) {
            if (!answer(input.role())) { continue; }
            long productId = numeric(input.productId());
            var file = files.stream().filter(f -> f.id == productId).findFirst().orElseThrow();
            check(!"STUDENT".equals(file.audienceRole) && !"COMBINED".equals(file.audienceRole), "题目主文件不能直接伪装为答案", 400);
            check(bindings.stream().noneMatch(v -> v.productId == productId && answer(v.role) && !work.id.equals(v.workId)), "答案已归属另一主成品", 409);
            var standalone = mapper.lockWorkByRoot(file.rootProductId);
            if (standalone != null && !standalone.id.equals(work.id) && "ACTIVE".equals(standalone.state)) {
                check(request.note() != null && !request.note().isBlank(), "将独立资料改归答案须填写核对依据", 400);
                var old = found(mapper.lockWork(standalone.id));
                var members = mapper.currentMembers(List.of(old.currentVersionId));
                check(old.mainProductId == productId && members.size() == 1 && "MAIN".equals(members.get(0).role)
                        && mapper.relationIdsForUpdate(old.id).isEmpty(), "该独立资料已有其他内容或关联，须先人工核对归属", 409);
                check(mapper.attachStandalone(old.id, old.rowVersion, System.currentTimeMillis()) == 1, "答案原主记录已变化", 409);
            }
            check(bindings.stream().noneMatch(v -> v.productId == productId && "MAIN".equals(v.role) && work.id.equals(v.workId)), "不能把本主成品的题目历史当成答案", 409);
        }
    }
    private boolean wouldRegress(ProductLibraryRows.Work work, ProductLibraryRows.File incoming, ProductLibraryModels.Register request) {
        if (work.currentVersionId == null) { return false; }
        var current = found(mapper.currentVersion(work.currentVersionId));
        var members = mapper.currentMembers(List.of(current.id));
        var currentFiles = mapper.currentFiles(members.stream().map(m -> m.productId).toList());
        var main = currentFiles.stream().filter(f -> f.id == current.mainProductId).findFirst().orElseThrow();
        if (incoming.versionNo < main.versionNo || (request.operationKey().startsWith("local:") && incoming.versionNo <= main.versionNo)) { return true; }
        var incomingFiles = mapper.currentFiles(request.files().stream().map(f -> numeric(f.productId())).toList());
        for (var old : members) {
            if (!answer(old.role)) { continue; }
            var next = request.files().stream().filter(f -> old.role.equals(f.role())).findFirst().orElse(null);
            if (next == null) { continue; }
            var prior = currentFiles.stream().filter(f -> f.id == old.productId).findFirst().orElseThrow();
            var newer = incomingFiles.stream().filter(f -> f.id == numeric(next.productId())).findFirst().orElseThrow();
            if (prior.rootProductId == newer.rootProductId && newer.versionNo < prior.versionNo) { return true; }
        }
        return false;
    }
    private static List<String> signature(List<ProductLibraryRows.QuestionLink> links) {
        return links.stream().map(q -> q.seq + ":" + q.questionId + ":" + q.stemHash).toList();
    }
    private ProductLibraryRows.Work createWork(ProductLibraryRows.File main, String actor) {
        var w = new ProductLibraryRows.Work(); w.id = id(); w.originKey = "legacy-root:" + main.rootProductId;
        w.mainRootId = main.rootProductId; w.title = title(main.title); w.subject = main.subject;
        w.resourceType = main.resourceType; w.state = "DRAFT"; w.rowVersion = 1;
        w.createBy = actor; w.createdAt = System.currentTimeMillis(); w.updatedAt = w.createdAt;
        mapper.insertWork(w); return w;
    }
    private static ProductLibraryRows.Version makeVersion(ProductLibraryRows.Work work, ProductLibraryModels.Register request, String fingerprint, String actor) {
        var v = new ProductLibraryRows.Version(); v.id = id(); v.workId = work.id;
        v.versionNo = work.currentVersionNo + 1; v.operationKey = request.operationKey(); v.requestHash = fingerprint;
        v.mainProductId = numeric(request.mainProductId()); v.state = "READY"; v.note = request.note();
        v.createBy = actor; v.createdAt = System.currentTimeMillis(); return v;
    }
    private void addMembers(String versionId, ProductLibraryModels.Register request) {
        String mainMemberId = id();
        var ordered = new ArrayList<>(request.files()); ordered.sort(Comparator.comparing(f -> "MAIN".equals(f.role()) ? 0 : 1));
        for (var file : ordered) {
            var m = new ProductLibraryRows.Member(); m.id = "MAIN".equals(file.role()) ? mainMemberId : id();
            m.versionId = versionId; m.productId = numeric(file.productId()); m.role = file.role(); m.pageCount = file.pageCount();
            m.answerForId = answer(file.role()) ? mainMemberId : null; mapper.insertMember(m);
        }
    }
    private static String fingerprint(ProductLibraryModels.Register request) {
        return hash(JSON.toJSONString(List.of(request.mainProductId(), request.files(), Objects.toString(request.note(), ""))));
    }
}
