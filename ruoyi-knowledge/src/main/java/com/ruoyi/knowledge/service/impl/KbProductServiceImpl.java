package com.ruoyi.knowledge.service.impl;

import static com.ruoyi.knowledge.service.impl.KnowledgeRules.changed;
import static com.ruoyi.knowledge.service.impl.KnowledgeRules.found;
import static com.ruoyi.knowledge.service.impl.KnowledgeRules.text;
import static com.ruoyi.knowledge.service.impl.KnowledgeRules.unreferenced;
import static com.ruoyi.knowledge.service.impl.KnowledgeRules.version;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONWriter;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.catalog.*;
import com.ruoyi.knowledge.delivery.DeliveryEvidence;
import com.ruoyi.knowledge.delivery.DeliveryVerifier;
import com.ruoyi.knowledge.domain.KbMaterial;
import com.ruoyi.knowledge.domain.KbProduct;
import com.ruoyi.knowledge.layout.KbSourceTemplateArchive;
import com.ruoyi.knowledge.mapper.KbMaterialMapper;
import com.ruoyi.knowledge.mapper.KbProductMapper;
import com.ruoyi.knowledge.service.IKbCatalogService;
import com.ruoyi.knowledge.service.IKbMaterialService;
import com.ruoyi.knowledge.service.IKbProductService;
import com.ruoyi.knowledge.storage.IKbAssetService;
import com.ruoyi.knowledge.storage.domain.KbAsset;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;

/** 成品文件不可变，修改版使用新的记录与资产。 */
@Service
public class KbProductServiceImpl implements IKbProductService {
    private final KbProductMapper mapper;
    private final DeliveryVerifier delivery;
    private final KbMaterialMapper materials;
    private final IKbAssetService assets;
    private final IKbMaterialService materialService;
    private final IKbCatalogService catalog;
    private final com.ruoyi.knowledge.review.KbReviewService reviews;
    private final com.ruoyi.knowledge.productlibrary.ProductLibraryRegistrar library;

    public KbProductServiceImpl(
            KbProductMapper mapper,
            KbMaterialMapper materials,
            IKbAssetService assets,
            IKbMaterialService materialService,
            IKbCatalogService catalog, com.ruoyi.knowledge.review.KbReviewService reviews,
            com.ruoyi.knowledge.productlibrary.ProductLibraryRegistrar library) {
        this(mapper, materials, assets, materialService, catalog, reviews, library, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public KbProductServiceImpl(KbProductMapper mapper, KbMaterialMapper materials, IKbAssetService assets,
            IKbMaterialService materialService, IKbCatalogService catalog,
            com.ruoyi.knowledge.review.KbReviewService reviews,
            com.ruoyi.knowledge.productlibrary.ProductLibraryRegistrar library, DeliveryVerifier delivery) {
        this.delivery = delivery;
        this.mapper = mapper;
        this.materials = materials;
        this.assets = assets;
        this.materialService = materialService;
        this.catalog = catalog;
        this.reviews = reviews;
        this.library = library;
    }

    public void prepareQuery(KbCatalogQuery query) {
        catalog.prepareQuery("PRODUCT", query);
    }

    public List<KbProduct> list(KbCatalogQuery query) {
        List<KbProduct> page = mapper.selectList(query);
        if (page.isEmpty()) return page;
        Map<Long, KbProduct> targets = new LinkedHashMap<>();
        page.forEach(row -> targets.put(row.getId(), row));
        catalog.enrichBatch("PRODUCT", targets);
        for (KbProduct row : page) {
            applyRenderSnapshot(row);
            row.setMatchedProductId(row.getId());
            java.util.ArrayList<String> reasons = new java.util.ArrayList<>();
            if (query.getOutlineId() != null
                    || query.getGrade() != null
                    || query.getTerm() != null
                    || query.getTextbookVersion() != null) reasons.add("命中本成品版本声明的教材范围");
            if (query.getKpId() != null)
                reasons.add("ACTUAL".equals(query.getCoverageMode()) ? "命中本版本题单考点" : "命中声明考点");
            row.setMatchReasons(reasons);
        }
        return page;
    }

    public KbProduct get(Long id) {
        KbProduct data = found(mapper.selectById(id));
        catalog.enrich("PRODUCT", id, data);
        applyRenderSnapshot(data);
        data.setMatchedProductId(id);
        return data;
    }

    private void applyRenderSnapshot(KbProduct data) {
        if (data.getRenderJobId() != null && data.getSnapshotJson() != null) {
            KbProductCatalogSnapshot snapshot =
                    com.alibaba.fastjson2.JSON.parseObject(
                            data.getSnapshotJson(), KbProductCatalogSnapshot.class);
            data.setQuestionRefs(snapshot.questionRefs());
            data.setReferenceSources(snapshot.referenceSources());
            data.setActualKpIds(snapshot.declaredKpIds());
        }
    }

    public List<KbProduct> versions(Long id) {
        KbProduct data = get(id);
        KbCatalogQuery query = new KbCatalogQuery();
        query.setRootProductId(data.getRootProductId());
        return list(query);
    }

    @com.ruoyi.knowledge.review.KbQualityWrite
    @Transactional
    public KbProduct create(KbProduct data) {
        return create(data, true, null, null);
    }

    @com.ruoyi.knowledge.review.KbQualityWrite
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public KbProduct createDelivery(KbProduct data, DeliveryEvidence evidence) {
        delivery.verify(data, evidence);
        return create(data, true, null, evidence);
    }

    @com.ruoyi.knowledge.review.KbQualityWrite
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public KbProduct create(KbProduct data, KbSourceTemplateArchive sourceTemplateArchive) {
        return create(data, true, sourceTemplateArchive, null);
    }

    @com.ruoyi.knowledge.review.KbQualityWrite
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public KbProduct createForComposition(KbProduct data) {
        if (data.getPrimaryProductId() != null) {
            throw new ServiceException("完整配套登记不能自动建立单件关联", 400);
        }
        return create(data, false, null, null);
    }

    private KbProduct create(KbProduct data, boolean registerStandalone, KbSourceTemplateArchive archive,
                             DeliveryEvidence evidence) {
        if (data.getRenderJobId() != null || data.getRenderOutputKey() != null)
            throw new ServiceException("生成依据只允许由后台任务归档", 403);
        data.setTitle(text(data.getTitle(), "成品标题", 300));
        if (data.getPreviousProductId() != null) {
            KbProduct previous = found(mapper.selectById(data.getPreviousProductId()));
            found(mapper.lockById(previous.getRootProductId()));
        }
        if (data.getExpectedMaterialRowVersion() != null && data.getMaterialId() == null)
            throw new ServiceException("expectedMaterialRowVersion须与materialId一起提交", 400);
        if (data.getMaterialId() != null) {
            KbMaterial locked = found(materials.lockById(data.getMaterialId()));
            if (data.getExpectedMaterialRowVersion() != null) {
                version(data.getExpectedMaterialRowVersion(), locked.getRowVersion());
                if (data.getQuestionRefs() == null)
                    throw new ServiceException("按专项版本归档须显式提交导出文件中的questionRefs", 400);
            }
        }
        KbMaterial material = null;
        if (data.getMaterialId() != null) {
            material = materialService.get(data.getMaterialId());
            if (data.getQuestionRefs() == null) {
                java.util.ArrayList<KbProductQuestionRef> refs = new java.util.ArrayList<>();
                int seq = 0;
                for (var q : material.getQuestions()) {
                    KbProductQuestionRef ref = new KbProductQuestionRef();
                    ref.setSeq(++seq);
                    ref.setQuestionId(q.getId());
                    ref.setQuestionRowVersion(q.getRowVersion());
                    ref.setStemHash(q.getStemHash());
                    refs.add(ref);
                }
                data.setQuestionRefs(refs);
            }
            if (data.getReferenceSources() == null) {
                java.util.ArrayList<KbProductReferenceSource> refs = new java.util.ArrayList<>();
                for (Long sourceId :
                        material.getReferenceSources().stream()
                                .map(com.ruoyi.knowledge.domain.KbMaterialReference::getSourceId)
                                .toList()) {
                    KbProductReferenceSource ref = new KbProductReferenceSource();
                    ref.setSourceId(sourceId);
                    refs.add(ref);
                }
                data.setReferenceSources(refs);
            }
        }
        catalog.prepareProduct(data, null);
        if (data.getQuestionRefs() != null && !data.getQuestionRefs().isEmpty())
            { reviews.assertUsable(data.getQuestionRefs().stream().map(KbProductQuestionRef::getQuestionId).distinct().toList()); }
        if (data.getPreviousProductId() != null) {
            KbProduct previous = get(data.getPreviousProductId());
            if (evidence != null) { evidence.sameEditionAs(previous); }
            if (!java.util.Objects.equals(audienceRole(previous), audienceRole(data)))
                throw new ServiceException("不同使用角色必须分别建立成品版本链", 409);
        }
        KbAsset asset = validate(data);
        if (evidence != null) { delivery.verifyFile(data, evidence, asset); }
        if (archive != null) {
            archive.verifyFile(asset, audienceRole(data));
            if ("INLINE_ANSWER".equals(archive.role()) != (data.getPrimaryProductId() != null)) {
                throw new ServiceException("源模板原位答案须关联主成品，学生版须单独登记", 400);
            }
        }
        if (data.getPrimaryProductId() != null) {
            verifyPairedSourceTemplate(data.getPrimaryProductId(), archive);
        }
        data.setSnapshotJson(productSnapshot(data, material, archive, evidence));
        return persistNewProduct(data, registerStandalone);
    }

    private KbProduct persistNewProduct(KbProduct data, boolean registerStandalone) {
        if (data.getPreviousProductId() != null) {
            KbProduct previous = found(mapper.selectById(data.getPreviousProductId()));
            data.setRootProductId(previous.getRootProductId());
            data.setVersionNo(mapper.nextVersion(previous.getRootProductId()));
        } else {
            data.setRootProductId(null);
            data.setVersionNo(1);
        }
        mapper.insert(data);
        if (data.getRootProductId() == null) mapper.initializeRoot(data.getId());
        catalog.persist("PRODUCT", data.getId(), data, data.getCreateBy(), true);
        KbProduct created = get(data.getId());
        if (registerStandalone) {
            if (data.getPrimaryProductId() != null) {
                library.registerAttached(created, data.getPrimaryProductId());
            } else {
                library.registerLocal(created);
            }
        }
        return created;
    }

    private void verifyPairedSourceTemplate(Long primaryProductId, KbSourceTemplateArchive answer) {
        KbProduct primary = found(mapper.selectById(primaryProductId));
        KbSourceTemplateArchive main = KbSourceTemplateArchive.readSnapshot(primary.getSnapshotJson());
        if ((main == null && answer != null) || (main != null && !main.sameSource(answer))) {
            throw new ServiceException("主文件与配套答案须绑定同一源模板版本及源文件", 409);
        }
        if (main != null && (!"STUDENT".equals(main.role()) || !"INLINE_ANSWER".equals(answer.role())
                || main.fileSha256().equals(answer.fileSha256()))) {
            throw new ServiceException("配套登记须使用学生版和原位答案版两份独立PDF", 409);
        }
    }

    private String productSnapshot(KbProduct data, KbMaterial material, KbSourceTemplateArchive archive,
                                   DeliveryEvidence evidence) {
        var catalogSnapshot = new KbProductCatalogSnapshot(
                "kb-product-snapshot/v2",
                data.getMaterialId(),
                material == null ? null : material.getRowVersion(),
                material == null ? null : material.getTitle(),
                data.getProfile(),
                data.getOutlineScopes(),
                data.getDeclaredKpIds(),
                data.getRegions(),
                data.getQuestionRefs(),
                data.getReferenceSources());
        String serialized = JSON.toJSONString(catalogSnapshot, JSONWriter.Feature.WriteLongAsString);
        if (archive == null && evidence == null) { return serialized; }
        var stored = JSON.parseObject(serialized);
        if (evidence != null) {
            stored.put("deliveryEvidence", evidence);
        } else {
            stored.put("v2Archive", archive);
        }
        return JSON.toJSONString(stored, JSONWriter.Feature.WriteLongAsString);
    }

    @com.ruoyi.knowledge.review.KbQualityWrite
    @Transactional
    public KbProduct update(KbProduct data) {
        found(mapper.lockById(data.getId()));
        KbProduct old = get(data.getId());
        if (data.getRenderJobId() != null && !data.getRenderJobId().equals(old.getRenderJobId())
                || data.getRenderOutputKey() != null
                        && !data.getRenderOutputKey().equals(old.getRenderOutputKey()))
            throw new ServiceException("生成依据不可修改", 409);
        data.setRenderJobId(old.getRenderJobId());
        data.setRenderOutputKey(old.getRenderOutputKey());
        version(data.getRowVersion(), old.getRowVersion());
        if (data.getAssetId() != null && !data.getAssetId().equals(old.getAssetId())
                || data.getMaterialId() != null && !data.getMaterialId().equals(old.getMaterialId())
                || data.getPreviousProductId() != null
                        && !data.getPreviousProductId().equals(old.getPreviousProductId()))
            throw new ServiceException("成品文件、生成专项及版本关系已冻结，请另存新版本", 409);
        if (data.getTitle() == null) data.setTitle(old.getTitle());
        if (data.getRemark() == null) data.setRemark(old.getRemark());
        data.setAssetId(old.getAssetId());
        data.setMaterialId(old.getMaterialId());
        data.setPreviousProductId(old.getPreviousProductId());
        data.setRootProductId(old.getRootProductId());
        data.setVersionNo(old.getVersionNo());
        data.setSnapshotJson(old.getSnapshotJson());
        catalog.prepareProduct(data, old);
        library.assertMetadataChange(old, data);
        if (old.getRenderOutputKey() != null
                && !old.getRenderOutputKey().equals(audienceRole(data)))
            throw new ServiceException("生成成品的使用角色由冻结输出确定，不能修改", 409);
        if (!java.util.Objects.equals(audienceRole(old), audienceRole(data))
                && (audienceRole(old) != null
                        || old.getPreviousProductId() != null
                        || mapper.countNewerVersions(old.getId()) != 0))
            throw new ServiceException("文件内容类型已固定，请通过主成品配套登记调整归属", 409);
        validate(data);
        changed(mapper.update(data));
        catalog.persist("PRODUCT", data.getId(), data, data.getUpdateBy(), false);
        if (data.getProfile() != null && "RETIRED".equals(data.getProfile().getCatalogStatus())) {
            mapper.excludeTemplateBindings(data.getId(), data.getUpdateBy());
        }
        return get(data.getId());
    }

    @com.ruoyi.knowledge.review.KbQualityWrite
    @Transactional
    public void delete(Long[] values) {
        for (Long id : values) {
            found(mapper.lockById(id));
            library.assertFileNotReferenced(id);
            unreferenced(mapper.countNewerVersions(id), "该成品还有后续版本引用，请从最新版本处理");
            deleteFileRecord(id);
        }
    }

    @com.ruoyi.knowledge.review.KbQualityWrite
    @Transactional
    public Removal removeFromLibrary(Long id, Long rowVersion, String actor) {
        if (id <= 0 || rowVersion == null || rowVersion < 0)
            throw new ServiceException("成品编号不正确或缺少版本号", 400);
        KbProduct current = found(mapper.lockById(id));
        version(rowVersion, current.getRowVersion());
        unreferenced(mapper.countDeliveryReferences(id, current.getAssetId()),
                "成品或同作品文件已关联发布或交付，请先处理对应发布或交付记录");
        Long renderJobId = current.getRenderJobId();
        if (renderJobId != null && !"SUCCEEDED".equals(mapper.selectRenderOutputStatus(renderJobId)))
            throw new ServiceException("成品所属生成任务尚未完成，请先处理生成任务", 409);
        if (renderJobId != null || library.fileReferenced(id) || mapper.countNewerVersions(id) > 0) {
            if (!"RETIRED".equals(mapper.selectCatalogStatus(id))) {
                changed(mapper.advanceRemovalVersion(id, rowVersion, actor));
                mapper.retireCatalog(id, actor);
            }
            mapper.excludeTemplateBindings(id, actor);
            return new Removal(RemovalMode.RETIRED);
        }
        deleteFileRecord(id);
        return new Removal(RemovalMode.DELETED);
    }

    private void deleteFileRecord(Long id) {
        catalog.delete("PRODUCT", id);
        changed(mapper.deleteById(id));
    }

    private KbAsset validate(KbProduct data) {
        data.setTitle(text(data.getTitle(), "成品标题", 300));
        KbAsset asset = assets.requireOriginal(data.getAssetId());
        if (data.getMaterialId() != null) found(materials.lockById(data.getMaterialId()));
        return asset;
    }

    private static String audienceRole(KbProduct data) {
        return data.getProfile() == null ? null : data.getProfile().getAudienceRole();
    }

    @com.ruoyi.knowledge.review.KbQualityWrite
    @Transactional
    public KbProduct catalog(Long id, KbCatalogCommand command, String actor) {
        KbProduct data = new KbProduct();
        data.setId(id);
        data.setRowVersion(command.getRowVersion());
        data.setUpdateBy(actor);
        data.setProfile(command.getProfile());
        data.setOutlineScopes(command.getOutlineScopes());
        data.setDeclaredKpIds(command.getDeclaredKpIds());
        data.setRegions(command.getRegions());
        data.setQuestionRefs(command.getQuestionRefs());
        data.setReferenceSources(command.getReferenceSources());
        return update(data);
    }
}
