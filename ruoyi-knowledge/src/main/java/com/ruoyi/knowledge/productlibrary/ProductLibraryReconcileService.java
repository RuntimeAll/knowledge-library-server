package com.ruoyi.knowledge.productlibrary;

import static com.ruoyi.knowledge.productlibrary.ProductLibrarySupport.check;
import static com.ruoyi.knowledge.productlibrary.ProductLibrarySupport.numeric;
import static com.ruoyi.knowledge.productlibrary.ProductLibrarySupport.legacyAnswer;
import com.ruoyi.knowledge.productlibrary.mapper.ProductLibraryMapper;
import java.util.List;
import java.util.Map;
import java.util.HashSet;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;

/** Explicit bounded additive migration. Each root commits independently and can be resumed by cursor. */
@Service
public class ProductLibraryReconcileService {
    private final ProductLibraryMapper mapper;
    private final ProductLibraryRegistrar registrar;
    private final TransactionTemplate transactions;
    public ProductLibraryReconcileService(ProductLibraryMapper mapper, ProductLibraryRegistrar registrar, PlatformTransactionManager manager) {
        this.mapper = mapper; this.registrar = registrar; this.transactions = new TransactionTemplate(manager);
    }
    public ProductLibraryModels.ReconcileResult reconcile(ProductLibraryModels.Reconcile request) {
        int limit = request.limit() == null ? 100 : request.limit();
        check(limit > 0 && limit <= 100, "迁入批次须为1至100", 400);
        long after = request.afterRootId() == null || "0".equals(request.afterRootId()) ? 0 : numeric(request.afterRootId());
        var roots = mapper.legacyRoots(after, limit + 1); boolean more = roots.size() > limit;
        var batch = more ? roots.subList(0, limit) : roots;
        if (batch.isEmpty()) { return new ProductLibraryModels.ReconcileResult(0, 0, 0, 0, String.valueOf(after), false); }
        var files = mapper.latestRootFiles(batch); int created = 0; int updated = 0; int pending = 0;
        var processedJobs = new HashSet<Long>();
        for (var file : files) {
            var before = mapper.workByRoot(file.rootProductId);
            if (file.renderJobId != null && processedJobs.add(file.renderJobId)) {
                var rendered = mapper.renderFiles(file.renderJobId);
                if (registrar.completeRender(file.renderJobId, rendered)) {
                    transactions.executeWithoutResult(s -> registrar.registerRenderFiles(file.renderJobId, rendered, Map.of()));
                }
            } else if (file.renderJobId == null) {
                transactions.executeWithoutResult(s -> registrar.registerLocalFile(file));
            }
            var now = mapper.workByRoot(file.rootProductId);
            if (before == null && now != null) { created++; }
            else if (before != null && now != null && before.rowVersion != now.rowVersion) { updated++; }
            if (legacyAnswer(file.audienceRole) && mapper.workForProducts(List.of(file.id)).isEmpty()) { pending++; }
        }
        return new ProductLibraryModels.ReconcileResult(batch.size(), created, updated, pending,
                String.valueOf(batch.get(batch.size() - 1)), more);
    }
}
