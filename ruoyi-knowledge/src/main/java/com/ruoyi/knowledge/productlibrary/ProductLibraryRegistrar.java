package com.ruoyi.knowledge.productlibrary;

import static com.ruoyi.knowledge.productlibrary.ProductLibrarySupport.check;
import static com.ruoyi.knowledge.productlibrary.ProductLibrarySupport.legacyAnswer;
import static com.ruoyi.knowledge.productlibrary.ProductLibrarySupport.answer;
import static com.ruoyi.knowledge.service.impl.KnowledgeRules.found;
import com.ruoyi.knowledge.domain.KbProduct;
import com.ruoyi.knowledge.layout.KbRenderOutput;
import com.ruoyi.knowledge.productlibrary.mapper.ProductLibraryMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import com.alibaba.fastjson2.JSON;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Trusted product/render completion adapter. It never opens files or bypasses their validation. */
@Service
public class ProductLibraryRegistrar {
    private final ProductLibraryMapper mapper;
    private final ProductLibraryWriteService writes;
    public ProductLibraryRegistrar(ProductLibraryMapper mapper, ProductLibraryWriteService writes) {
        this.mapper = mapper; this.writes = writes;
    }
    @Transactional
    public void registerLocal(KbProduct product) {
        if (product.getRenderJobId() != null) { return; }
        registerLocalFile(found(mapper.files(List.of(product.getId())).stream().findFirst().orElse(null)));
    }
    void registerLocalFile(ProductLibraryRows.File file) {
        var priorWork = mapper.workByRoot(file.rootProductId);
        if (priorWork != null && "ATTACHED".equals(priorWork.state)) { return; }
        if (legacyAnswer(file.audienceRole) || !"READY".equals(file.assetStatus) || "RETIRED".equals(file.catalogStatus)) { return; }
        if (mapper.bindings(List.of(file.id)).stream().anyMatch(b -> answer(b.role)) || mapper.agentBoundSupplement(file.id)) { return; }
        var input = new ProductLibraryModels.FileInput(String.valueOf(file.id), "MAIN", file.pageCount);
        var request = new ProductLibraryModels.Register("local:" + file.id, null, null, String.valueOf(file.id), List.of(input), "独立成品归档；沿用原文件与版本身份");
        writes.registerAutomatic(request, file.createBy);
    }
    @Transactional
    public void registerAttached(KbProduct answerProduct, long mainProductId) {
        var files = mapper.files(List.of(mainProductId, answerProduct.getId()));
        check(files.size() == 2, "题目或答案文件不存在", 409);
        var main = files.stream().filter(f -> f.id == mainProductId).findFirst().orElseThrow();
        check(!legacyAnswer(main.audienceRole), "答案不能挂在另一个答案下面", 400);
        var work = mapper.workByRoot(main.rootProductId);
        if (work == null) { registerLocalFile(main); work = found(mapper.workByRoot(main.rootProductId)); }
        var version = found(mapper.version(work.currentVersionId));
        check(version.mainProductId == mainProductId, "题目已更新，请选择当前题目版本", 409);
        var answerFile = files.stream().filter(f -> f.id == answerProduct.getId()).findFirst().orElseThrow();
        String role = "ANSWER_ONLY".equals(answerFile.audienceRole) ? "ANSWER_ONLY" : "ANSWER_INLINE";
        var input = new ArrayList<ProductLibraryModels.FileInput>();
        for (var member : mapper.members(List.of(version.id))) {
            if (!member.role.equals(role)) { input.add(new ProductLibraryModels.FileInput(String.valueOf(member.productId), member.role, member.pageCount)); }
        }
        input.add(new ProductLibraryModels.FileInput(String.valueOf(answerFile.id), role, answerFile.pageCount));
        writes.registerAutomatic(new ProductLibraryModels.Register("attach:" + answerFile.id + ":" + mainProductId,
                work.id, null, String.valueOf(mainProductId), input, "归档调用方明确核对并指定题目文件" + mainProductId), answerFile.createBy);
    }
    @Transactional
    public void registerRender(long jobId, List<KbRenderOutput> outputs) {
        var files = mapper.renderFiles(jobId);
        if (files.isEmpty()) { return; }
        Map<Long, Integer> pages = outputs == null ? Map.of() : outputs.stream()
                .filter(o -> o.getProductId() != null && o.getPageCount() != null)
                .collect(Collectors.toMap(KbRenderOutput::getProductId, KbRenderOutput::getPageCount));
        registerRenderFiles(jobId, files, pages);
    }
    void registerRenderFiles(long jobId, List<ProductLibraryRows.File> files, Map<Long, Integer> pages) {
        check(completeRender(jobId, files), "生成任务尚未形成成功完整配套", 409);
        var main = files.stream().filter(f -> "STUDENT".equals(f.renderOutputKey)).findFirst().orElse(null);
        if (main == null) { return; }
        var input = files.stream().map(f -> new ProductLibraryModels.FileInput(String.valueOf(f.id),
                f.id == main.id ? "MAIN" : "ANSWER_ONLY".equals(f.audienceRole) ? "ANSWER_ONLY" : "ANSWER_INLINE",
                pages.getOrDefault(f.id, f.pageCount))).toList();
        writes.registerAutomatic(new ProductLibraryModels.Register("render:" + jobId, null, null,
                String.valueOf(main.id), input, "正式生成任务" + jobId + "完成时原子固定同一冻结题单的配套文件"), main.createBy);
    }
    boolean completeRender(long jobId, List<ProductLibraryRows.File> files) {
        var state = mapper.renderState(jobId);
        if (state == null || !"SUCCEEDED".equals(state.state)) { return false; }
        var expected = state.rolesJson == null ? List.<String>of() : JSON.parseArray(state.rolesJson, String.class);
        var actual = files.stream().map(f -> f.renderOutputKey).collect(Collectors.toSet());
        return !expected.isEmpty() && actual.equals(Set.copyOf(expected)) && actual.size() == files.size()
                && files.stream().allMatch(f -> "READY".equals(f.assetStatus) && !"RETIRED".equals(f.catalogStatus));
    }
    /** Metadata correction must not contradict an existing primary/answer identity. */
    public void assertMetadataChange(KbProduct oldProduct, KbProduct changed) {
        String before = oldProduct.getProfile() == null ? null : oldProduct.getProfile().getAudienceRole();
        String next = changed.getProfile() == null ? before : changed.getProfile().getAudienceRole();
        if (java.util.Objects.equals(before, next)) { return; }
        var bindings = mapper.bindings(List.of(oldProduct.getId()));
        check(bindings.stream().noneMatch(b -> "ACTIVE".equals(b.state) && "MAIN".equals(b.role) && legacyAnswer(next)),
                "该文件已作为题目主内容，须先明确答案归属后再调整身份", 409);
        check(bindings.stream().noneMatch(b -> answer(b.role) && ("STUDENT".equals(next) || "COMBINED".equals(next))),
                "该文件已作为附属答案，不能改成独立题目身份", 409);
    }
    public boolean fileReferenced(Long productId) {
        return mapper.fileReferences(productId) > 0;
    }

    public void assertFileNotReferenced(Long productId) {
        check(!fileReferenced(productId), "文件仍被主成品或历史配套引用", 409);
    }
    @Transactional
    public void registerCompleted(List<Long> productIds) {
        if (productIds == null || productIds.isEmpty()) { return; }
        var files = mapper.files(productIds);
        check(files.size() == productIds.size(), "完成回传成品文件不存在", 409);
        check(files.stream().allMatch(f -> "READY".equals(f.assetStatus) && !"RETIRED".equals(f.catalogStatus)), "完成回传文件尚未就绪或已停用", 409);
        if (mapper.fixedComposition(productIds, productIds.size()) > 0) { return; }
        var jobs = files.stream().map(f -> f.renderJobId).filter(java.util.Objects::nonNull).distinct().toList();
        if (!jobs.isEmpty()) {
            check(jobs.size() == 1 && files.stream().allMatch(f -> jobs.get(0).equals(f.renderJobId)), "不能混用不同生成任务的题目和答案", 409);
            var jobFiles = mapper.renderFiles(jobs.get(0));
            check(jobFiles.size() == productIds.size() && jobFiles.stream().allMatch(f -> productIds.contains(f.id)), "完成回传缺少生成任务的完整配套", 409);
            registerRenderFiles(jobs.get(0), jobFiles, Map.of());
        } else {
            for (var file : files) {
                if (!legacyAnswer(file.audienceRole)) { registerLocalFile(file); }
            }
        }
        check(mapper.fixedComposition(productIds, productIds.size()) > 0, "完成回传必须对应一套已明确配对的主成品", 409);
    }
}
