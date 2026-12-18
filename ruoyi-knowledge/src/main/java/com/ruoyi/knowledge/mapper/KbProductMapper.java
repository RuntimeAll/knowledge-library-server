package com.ruoyi.knowledge.mapper;

import com.ruoyi.knowledge.domain.KbProduct;

import java.util.List;
import org.apache.ibatis.annotations.Param;

public interface KbProductMapper {
    KbProduct selectById(Long id);

    KbProduct lockById(Long id);

    List<KbProduct> selectList(com.ruoyi.knowledge.catalog.KbCatalogQuery query);

    int insert(KbProduct entity);

    int update(KbProduct entity);

    int completeQuestionRoster(KbProduct entity);

    int markQuestionRosterDeclared(@Param("id") Long id, @Param("actor") String actor);

    int deleteById(Long id);

    int initializeRoot(Long id);

    int nextVersion(Long rootId);

    long countNewerVersions(Long id);

    long countDeliveryReferences(@Param("id") Long id, @Param("assetId") Long assetId);

    String selectCatalogStatus(Long id);

    String selectRenderOutputStatus(Long jobId);

    int advanceRemovalVersion(@Param("id") Long id, @Param("rowVersion") Long rowVersion,
                              @Param("actor") String actor);

    int retireCatalog(@Param("id") Long id, @Param("actor") String actor);
    int excludeTemplateBindings(@Param("id") Long id, @Param("actor") String actor);
}
