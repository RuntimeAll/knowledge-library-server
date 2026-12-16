package com.ruoyi.knowledge.mapper;

import com.ruoyi.knowledge.layout.KbExperienceProductBindingService.Manual;
import com.ruoyi.knowledge.layout.KbExperienceProductBindingService.Row;
import java.util.List;
import org.apache.ibatis.annotations.Param;

public interface KbExperienceProductBindingMapper {
    long count(@Param("id") long id, @Param("templateVersionId") Long templateVersionId, @Param("keyword") String keyword);
    List<Row> list(@Param("id") long id, @Param("templateVersionId") Long templateVersionId,
                   @Param("keyword") String keyword, @Param("productId") Long productId,
                   @Param("offset") long offset, @Param("limit") int limit);
    Long product(@Param("productId") long productId);
    Long lockProduct(@Param("productId") long productId);
    String productCatalogStatus(@Param("productId") long productId);
    Manual manual(@Param("id") long id, @Param("productId") long productId);
    Manual lockManual(@Param("id") long id, @Param("productId") long productId);
    int insert(@Param("id") long id, @Param("productId") long productId, @Param("versionId") Long versionId,
               @Param("state") String state, @Param("actor") String actor);
    int update(@Param("id") long id, @Param("productId") long productId, @Param("versionId") Long versionId,
               @Param("state") String state, @Param("actor") String actor, @Param("rowVersion") long rowVersion);
    long boundDirectory(@Param("id") long id);
    long boundVersion(@Param("versionId") long versionId);
    long archivedDirectory(@Param("id") long id);
    long frozenClientDirectory(@Param("id") long id);
    int deleteExclusions(@Param("id") long id);
}
