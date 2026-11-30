package com.ruoyi.knowledge.productlibrary;

import static com.ruoyi.knowledge.productlibrary.ProductLibrarySupport.check;
import static com.ruoyi.knowledge.productlibrary.ProductLibrarySupport.numeric;
import com.ruoyi.knowledge.productlibrary.mapper.ProductLibraryPointMapper;
import com.ruoyi.knowledge.service.impl.KnowledgeDictionary;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Three bounded queries per picker page, including ancestors for the entire page in one batch. */
@Service
@Transactional(readOnly=true)
public class ProductLibraryPointService {
    private final ProductLibraryPointMapper mapper;
    private final KnowledgeDictionary dictionary;
    public ProductLibraryPointService(ProductLibraryPointMapper mapper, KnowledgeDictionary dictionary) {
        this.mapper = mapper; this.dictionary = dictionary;
    }
    public ProductLibraryPointModels.Page list(ProductLibraryPointQuery query) {
        if (query.getParentId() == null) { query.setParentId("0"); }
        if (!"0".equals(query.getParentId())) { numeric(query.getParentId()); }
        if (query.getOutlineId() != null) { numeric(query.getOutlineId()); }
        check(query.getKeyword() == null || query.getKeyword().length() <= 200, "考点搜索条件过长", 400);
        if (query.getKeyword() != null) { query.setKeyword(query.getKeyword().trim()); }
        dictionary.validate("kb_subject", query.getSubject(), "subject");
        int page = query.getPageNum() == null ? 1 : query.getPageNum();
        int size = query.getPageSize() == null ? 20 : query.getPageSize();
        check(page > 0 && size > 0 && size <= 100, "页码须为正数，页长为1至100", 400);
        long total = mapper.count(query); var rows = mapper.list(query, (long) (page - 1) * size, size);
        var ancestors = rows.isEmpty() ? Map.<Long, List<ProductLibraryPointModels.Ancestor>>of()
                : mapper.ancestors(rows.stream().map(r -> r.id).toList()).stream().collect(Collectors.groupingBy(a -> a.rootId));
        var result = rows.stream().map(r -> new ProductLibraryPointModels.Point(String.valueOf(r.id), r.label,
                r.parentId == null ? "0" : String.valueOf(r.parentId), r.hasChildren, path(r.id, ancestors.getOrDefault(r.id, List.of())))).toList();
        return new ProductLibraryPointModels.Page(result, total, page, size);
    }
    private static List<ProductLibraryPointModels.PathItem> path(long id, List<ProductLibraryPointModels.Ancestor> ancestors) {
        var byId = ancestors.stream().collect(Collectors.toMap(a -> a.id, a -> a));
        var path = new ArrayList<ProductLibraryPointModels.PathItem>(); var seen = new HashSet<Long>();
        Long current = id;
        while (current != null) {
            check(seen.add(current), "考点层级存在循环", 409); var row = byId.get(current);
            check(row != null, "考点父链不完整", 409);
            path.add(new ProductLibraryPointModels.PathItem(String.valueOf(row.id), row.label)); current = row.parentId;
        }
        Collections.reverse(path); return List.copyOf(path);
    }
}
