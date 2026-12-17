package com.ruoyi.knowledge.composition;

import java.util.List;
import java.util.function.Supplier;

import org.springframework.stereotype.Service;

import com.github.pagehelper.Page;
import com.github.pagehelper.PageHelper;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.mapper.KbCatalogMapper;
import com.ruoyi.knowledge.mapper.KbCompositionCatalogMapper;
import com.ruoyi.knowledge.mapper.KbCompositionMapper;
import com.ruoyi.knowledge.service.impl.KnowledgeRules;

@Service
public class KbCompositionCatalogService {
    private final KbCompositionCatalogMapper catalog;
    private final KbCompositionMapper compositions;
    private final KbCatalogMapper sourceCatalog;

    public KbCompositionCatalogService(KbCompositionCatalogMapper catalog, KbCompositionMapper compositions,
            KbCatalogMapper sourceCatalog) {
        this.catalog = catalog;
        this.compositions = compositions;
        this.sourceCatalog = sourceCatalog;
    }

    public record Result<T>(List<T> rows, long total) {
    }

    public Result<KbCompositionQuery.Entry> list(KbCompositionQuery.Filters filters, int pageNum, int pageSize) {
        List<String> regionCodes = regionCodes(filters.regionCode());
        return page(pageNum, pageSize, () -> catalog.list(filters, regionCodes));
    }

    private List<String> regionCodes(String code) {
        if (code == null) {
            return List.of();
        }
        if ("CN".equals(code) || "00000000".equals(code)) {
            return List.of("CN", "00000000");
        }
        List<String> descendants = sourceCatalog.descendantRegions(code);
        if (descendants.isEmpty()) {
            throw new ServiceException("卷库地区代码不存在", 400);
        }
        return descendants;
    }

    public Result<KbCompositionQuery.Version> versions(long id, int pageNum, int pageSize) {
        KnowledgeRules.found(compositions.currentVersion(id));
        return page(pageNum, pageSize, () -> catalog.versions(id));
    }

    private <T> Result<T> page(int pageNum, int pageSize, Supplier<List<T>> query) {
        if (pageNum < 1 || pageSize < 1 || pageSize > 100) {
            throw new ServiceException("分页需 pageNum≥1，pageSize 为 1 至 100", 400);
        }
        try (Page<T> page = PageHelper.<T>startPage(pageNum, pageSize).setReasonable(false)) {
            return new Result<>(query.get(), page.getTotal());
        }
    }
}
