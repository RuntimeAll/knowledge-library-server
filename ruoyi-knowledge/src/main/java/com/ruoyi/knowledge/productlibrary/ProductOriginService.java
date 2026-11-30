package com.ruoyi.knowledge.productlibrary;

import com.ruoyi.common.utils.SecurityUtils;
import com.ruoyi.knowledge.productlibrary.mapper.ProductLibraryMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.ruoyi.knowledge.productlibrary.ProductLibrarySupport.check;

@Service
public class ProductOriginService {
    private final ProductLibraryMapper mapper;
    private final ProductLibraryQueryService queries;

    public ProductOriginService(ProductLibraryMapper mapper, ProductLibraryQueryService queries) {
        this.mapper = mapper;
        this.queries = queries;
    }

    @Transactional(readOnly=true)
    public ProductLibraryModels.OriginPage list(String workId, String versionId, int page, int size) {
        check(page > 0 && size > 0 && size <= 100, "页码须为正数，页长为1至100", 400);
        queries.version(workId, versionId);
        var query = new ProductLibraryRows.OriginQuery(workId, versionId, String.valueOf(SecurityUtils.getUserId()),
                (long) (page - 1) * size, size);
        long total = mapper.countOrigins(query);
        var rows = mapper.origins(query).stream().map(r -> new ProductLibraryModels.Origin(
                r.taskId, r.submissionId, r.revision, r.executionId, r.attemptNo, r.resultId, r.resultVersion,
                r.manifestHash, r.createdAt)).toList();
        boolean legacy = total == 0 && mapper.hasUnverifiedOriginCandidate(query);
        return new ProductLibraryModels.OriginPage(rows, total, page, size,
                total > 0 ? "VERIFIED" : legacy ? "LEGACY_UNVERIFIED" : "NO_VERIFIED_LINK",
                legacy ? "存在待核对的历史结果，无法证明它是所选成品版本的来源。" : null);
    }
}
