package com.ruoyi.knowledge.productlibrary;

import static com.ruoyi.knowledge.productlibrary.ProductLibrarySupport.check;
import static com.ruoyi.knowledge.productlibrary.ProductLibrarySupport.hash;
import static com.ruoyi.knowledge.productlibrary.ProductLibrarySupport.id;
import static com.ruoyi.knowledge.productlibrary.ProductLibrarySupport.title;
import static com.ruoyi.knowledge.service.impl.KnowledgeRules.found;
import com.alibaba.fastjson2.JSON;
import com.ruoyi.common.utils.SecurityUtils;
import com.ruoyi.knowledge.productlibrary.mapper.ProductLibraryMapper;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ProductLibraryRelationService {
    private final ProductLibraryMapper mapper;
    public ProductLibraryRelationService(ProductLibraryMapper mapper) { this.mapper = mapper; }
    @Transactional
    public ProductLibraryModels.RelationView relate(String workId, ProductLibraryModels.Relate request) {
        check(!workId.equals(request.workId()), "不能关联成品自身", 400);
        mapper.lockGraph();
        found(mapper.lockWork(workId));
        var work = found(mapper.work(workId)); var other = found(mapper.work(request.workId()));
        String fingerprint = hash(JSON.toJSONString(List.of(request.workId(), request.type(), Objects.toString(request.baseVersionId(), ""), Objects.toString(request.note(), ""))));
        var old = mapper.relationByKey(workId, request.operationKey());
        if (old != null) {
            check(fingerprint.equals(old.requestHash), "同一关联键不能用于不同关系", 409);
            return view(old, other, "RELATED".equals(old.type) ? "RELATED" : "SOURCE");
        }
        check(String.valueOf(work.rowVersion).equals(request.expectedRowVersion()), "主成品已变化，请刷新", 409);
        check("ACTIVE".equals(work.state) && "ACTIVE".equals(other.state) && !"RETIRED".equals(work.catalogStatus) && !"RETIRED".equals(other.catalogStatus), "只能关联已就绪主成品", 409);
        check(work.subject == null || other.subject == null || work.subject.equals(other.subject), "关联成品学科不一致", 409);
        check("RELATED".equals(request.type()) || "DERIVED".equals(request.type()), "关联类型无效", 400);
        if ("DERIVED".equals(request.type())) { validateDerivation(workId, request); }
        else { check(request.baseVersionId() == null, "普通关联不填写派生版本", 400); }
        check(mapper.relation(workId, other.id, request.type()) == null, "该关系已存在", 409);
        var r = new ProductLibraryRows.Relation(); r.id = id(); r.workId = workId; r.relatedWorkId = other.id;
        r.type = request.type(); r.baseVersionId = request.baseVersionId(); r.operationKey = request.operationKey();
        r.requestHash = fingerprint; r.note = request.note(); r.createBy = SecurityUtils.getUsername(); r.createdAt = System.currentTimeMillis();
        mapper.insertRelation(r); check(mapper.touch(workId, work.rowVersion, r.createdAt) == 1, "主成品已变化", 409);
        return view(r, other, "RELATED".equals(r.type) ? "RELATED" : "SOURCE");
    }
    private void validateDerivation(String workId, ProductLibraryModels.Relate request) {
        check(request.baseVersionId() != null, "派生关系必须指向实际使用的具体版本", 400);
        var version = found(mapper.version(request.baseVersionId()));
        check(request.workId().equals(version.workId) && "READY".equals(version.state), "派生依据版本不属于参考成品或已停用", 409);
        check(mapper.reaches(request.workId(), workId) == 0, "派生关系不能形成循环", 409);
    }
    private static ProductLibraryModels.RelationView view(ProductLibraryRows.Relation r, ProductLibraryRows.Work other, String direction) {
        return new ProductLibraryModels.RelationView(r.id, other.id, title(other.title), r.type, r.baseVersionId, other.currentVersionNo, direction);
    }
}
