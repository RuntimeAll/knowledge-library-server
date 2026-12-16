package com.ruoyi.knowledge.mapper;

import com.ruoyi.knowledge.domain.KbOutline;

import java.util.List;
import org.apache.ibatis.annotations.Param;

public interface KbOutlineMapper {
    KbOutline selectById(Long id);

    KbOutline lockById(Long id);

    List<KbOutline> selectList(KbOutline query);

    List<KbOutline> selectConfirmedTeacherDirectory(KbOutline query);
    boolean existsDraftTeacherDirectory(KbOutline query);

    long countMatchingTextbook(KbOutline entity);

    int insert(KbOutline entity);

    int update(KbOutline entity);
    int completeVerification(KbOutline entity);

    int updateCoverage(KbOutline entity);

    int preserveNodeReviewStamp(@Param("outlineId") long outlineId, @Param("nodeId") long nodeId,
            @Param("nodeVersion") long nodeVersion);

    int clearNodeReviewStamp(@Param("outlineId") long outlineId, @Param("nodeId") long nodeId);

    int deleteById(Long id);

    long countNodes(Long id);
    List<String> selectTextbookVersions();
    long countCatalogReferences(Long id);
    long countNodeCatalogReferences(Long id);
}
