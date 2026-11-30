package com.ruoyi.knowledge.productlibrary;

import static com.ruoyi.knowledge.productlibrary.ProductLibrarySupport.answer;
import static com.ruoyi.knowledge.productlibrary.ProductLibrarySupport.check;
import static com.ruoyi.knowledge.productlibrary.ProductLibrarySupport.hash;
import static com.ruoyi.knowledge.productlibrary.ProductLibrarySupport.legacyAnswer;
import static com.ruoyi.knowledge.productlibrary.ProductLibrarySupport.numeric;

import com.alibaba.fastjson2.JSON;
import com.ruoyi.knowledge.catalog.KbCatalogProfile;
import com.ruoyi.knowledge.catalog.ProductResourceTypes;
import com.ruoyi.knowledge.domain.KbProduct;
import com.ruoyi.knowledge.dto.KbAgentProductCompositionRequest;
import com.ruoyi.knowledge.dto.KbAgentProductCompositionRequest.FileInput;
import com.ruoyi.knowledge.mapper.KbAgentSubmissionMapper;
import com.ruoyi.knowledge.productlibrary.mapper.ProductLibraryMapper;
import com.ruoyi.knowledge.review.KbQualityWrite;
import com.ruoyi.knowledge.service.IKbProductService;
import com.ruoyi.knowledge.storage.IKbAssetService;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Claims one owner key and commits the files, full composition, and recovery reference together. */
@Service
public class AgentProductCompositionService {
    private static final String OPERATION = "COMPOSITION";
    private final KbAgentSubmissionMapper submissions;
    private final IKbProductService products;
    private final IKbAssetService assets;
    private final ProductLibraryMapper library;
    private final ProductLibraryWriteService writes;

    public AgentProductCompositionService(KbAgentSubmissionMapper submissions, IKbProductService products,
            IKbAssetService assets, ProductLibraryMapper library, ProductLibraryWriteService writes) {
        this.submissions = submissions;
        this.products = products;
        this.assets = assets;
        this.library = library;
        this.writes = writes;
    }

    @KbQualityWrite
    @Transactional
    public ProductLibraryModels.VersionView archive(KbAgentProductCompositionRequest request, String actor) {
        validate(request);
        String externalKey = request.externalKey();
        String requestHash = hash(JSON.toJSONString(request));
        String operationKey = libraryKey(actor, externalKey);
        submissions.claim(actor, OPERATION, externalKey, requestHash);
        var saved = submissions.lock(actor, OPERATION, externalKey);
        check(saved != null && requestHash.equals(saved.getRequestHash()), "同一外部标识不能用于不同配套", 409);
        if (saved.getResourceId() != null) {
            return exactVersion(saved.getResourceId(), operationKey, actor);
        }

        var previous = verifyPrevious(request, actor);
        verifyAssets(request.files(), actor);
        var members = new ArrayList<ProductLibraryModels.FileInput>(request.files().size());
        for (var file : request.files()) {
            var savedFile = products.createForComposition(product(request, file, actor));
            members.add(new ProductLibraryModels.FileInput(String.valueOf(savedFile.getId()), file.role(), file.pageCount()));
        }
        String mainId = members.get(0).productId();
        var work = writes.registerForComposition(new ProductLibraryModels.Register(operationKey, request.priorWorkId(),
                previous == null ? null : String.valueOf(previous.rowVersion), mainId, members, request.note()), actor);
        check(work.currentVersion() != null && "READY".equals(work.currentVersion().status()),
                "完整配套未就绪", 409);
        check(submissions.complete(actor, OPERATION, externalKey, numeric(mainId)) == 1, "配套回执已变化", 409);
        return exactVersion(numeric(mainId), operationKey, actor);
    }

    @Transactional(readOnly = true)
    public ProductLibraryModels.VersionView find(String externalKey, String actor) {
        validateKey(externalKey);
        var mainId = submissions.findResource(actor, OPERATION, externalKey);
        return mainId == null ? null : exactVersion(mainId, libraryKey(actor, externalKey), actor);
    }

    private ProductLibraryModels.VersionView exactVersion(long mainId, String operationKey, String actor) {
        var row = library.agentArchivedVersion(mainId, operationKey, actor);
        check(row != null && "READY".equals(row.state), "未能查回已登记的准确配套版本", 409);
        var files = library.members(List.of(row.id)).stream().map(ProductLibraryQueryService::fileView).toList();
        check(!files.isEmpty() && files.get(0).productId().equals(String.valueOf(mainId)), "配套主文件不符", 409);
        return new ProductLibraryModels.VersionView(row.id, row.workId, row.versionNo, row.state, files, row.createdAt, row.note);
    }

    private ProductLibraryRows.Work verifyPrevious(KbAgentProductCompositionRequest request, String actor) {
        var previousIds = request.files().stream().map(FileInput::previousProductId).filter(Objects::nonNull)
                .map(ProductLibrarySupport::numeric).toList();
        if (request.priorWorkId() == null) {
            check(previousIds.isEmpty(), "新配套不能指定旧文件", 400);
            return null;
        }
        check(request.files().get(0).previousProductId() != null && new HashSet<>(previousIds).size() == previousIds.size(),
                "续作需指定原主文件且不能重复引用旧文件", 400);
        var priorFiles = library.files(previousIds);
        check(priorFiles.size() == previousIds.size() && priorFiles.stream().allMatch(f -> actor.equals(f.createBy)),
                "旧文件不存在或不属于当前账号", 403);
        var roots = priorFiles.stream().map(f -> f.rootProductId).distinct().sorted().toList();
        check(library.lockRoots(roots).size() == roots.size(), "旧文件版本链已变化", 409);

        var work = library.lockWork(request.priorWorkId());
        check(work != null && actor.equals(work.createBy), "旧成品组不存在或不属于当前账号", 403);
        check("ACTIVE".equals(work.state) && request.priorVersionId().equals(work.currentVersionId),
                "所选旧版已不是当前配套，不能覆盖更新版本", 409);
        var version = library.currentVersion(work.currentVersionId);
        check(version != null && actor.equals(version.createBy) && work.id.equals(version.workId)
                && "READY".equals(version.state), "旧配套版不可续作", 409);
        check(request.subject().equals(work.subject)
                && ProductResourceTypes.canonical(request.resourceType()).equals(ProductResourceTypes.canonical(work.resourceType)),
                "不能改变旧成品组的学科或资料类型", 409);
        var oldMembers = library.currentMembers(List.of(version.id));
        for (var file : request.files()) {
            if (file.previousProductId() != null) {
                long id = numeric(file.previousProductId());
                check(oldMembers.stream().anyMatch(old -> old.productId == id && file.role().equals(old.role)),
                        "旧文件不在选定版次的对应角色中", 409);
            }
        }
        return work;
    }

    private void verifyAssets(List<FileInput> inputs, String actor) {
        var sorted = inputs.stream().sorted(java.util.Comparator.comparingLong(f -> numeric(f.assetId()))).toList();
        for (var input : sorted) {
            var asset = assets.requireOriginal(numeric(input.assetId()));
            check("PRODUCT_ORIGINAL".equals(asset.getPurpose()) && actor.equals(asset.getCreateBy()),
                    "配套必须使用本人成品资产", 403);
            check(input.sha256().equals(asset.getSha256()) && Objects.equals(input.size(), asset.getFileSize()),
                    "配套文件字节事实与已上传资产不符", 409);
            String mime = asset.getContentType();
            check(("application/pdf".equals(mime) && input.pageCount() != null)
                    || ("text/html".equals(mime) && input.pageCount() == null), "仅支持已核对的 PDF 或 HTML 配套", 400);
        }
    }

    private static KbProduct product(KbAgentProductCompositionRequest request, FileInput file, String actor) {
        KbProduct product = new KbProduct();
        product.setTitle(file.title());
        product.setAssetId(numeric(file.assetId()));
        product.setPreviousProductId(file.previousProductId() == null ? null : numeric(file.previousProductId()));
        product.setRemark(request.note());
        product.setCreateBy(actor);
        var profile = new KbCatalogProfile();
        profile.setSubject(request.subject());
        profile.setResourceType(request.resourceType());
        if (file.audienceRole() != null) {
            profile.setAudienceRole(file.audienceRole());
        }
        product.setProfile(profile);
        if ("MAIN".equals(file.role()) || answer(file.role())) {
            product.setQuestionRefs(request.questionRefs());
        }
        return product;
    }

    private static void validate(KbAgentProductCompositionRequest request) {
        check(request != null && request.files() != null && !request.files().isEmpty() && request.files().size() <= 12,
                "配套需要 1 至 12 个文件", 400);
        validateKey(request.externalKey());
        check((request.priorWorkId() == null) == (request.priorVersionId() == null),
                "续作须同时指定旧成品组和准确版次", 400);
        var usedAssets = new HashSet<Long>();
        int mains = 0;
        int answers = 0;
        for (var file : request.files()) {
            check(file != null && file.role() != null && ProductLibrarySupport.ROLES.contains(file.role())
                    && usedAssets.add(numeric(file.assetId())), "配套文件资产不能重复、角色须有效", 400);
            if ("MAIN".equals(file.role())) {
                mains++;
            }
            if (answer(file.role())) {
                answers++;
                String audience = "ANSWER_INLINE".equals(file.role()) ? "INLINE_ANSWER" : "ANSWER_ONLY";
                check(audience.equals(file.audienceRole()), "答案类型与文件角色不符", 400);
            } else {
                check(!legacyAnswer(file.audienceRole()), "答案不能登记为其他角色", 400);
            }
        }
        check(mains == 1 && "MAIN".equals(request.files().get(0).role()) && answers <= 1,
                "配套需要一个首位主文件，最多一个答案文件", 400);
        check(answers == 0 || request.note() != null && !request.note().isBlank(), "答案配套需要核对说明", 400);
    }

    private static void validateKey(String key) {
        check(key != null && key.matches("[A-Za-z0-9_.:-]{1,128}"), "配套登记键无效", 400);
    }

    private static String libraryKey(String actor, String externalKey) {
        return "agent-composition:" + hash(actor.length() + ":" + actor + externalKey);
    }
}
