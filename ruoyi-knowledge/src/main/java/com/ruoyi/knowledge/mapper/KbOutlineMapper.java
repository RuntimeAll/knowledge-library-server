package com.ruoyi.knowledge.mapper;

import com.ruoyi.knowledge.domain.KbOutline;

import java.util.List;

public interface KbOutlineMapper {
    KbOutline selectById(Long id);

    KbOutline lockById(Long id);

    List<KbOutline> selectList(KbOutline query);

    List<KbOutline> selectConfirmedTeacherDirectory(KbOutline query);

    long countMatchingTextbook(KbOutline entity);

    int insert(KbOutline entity);

    int update(KbOutline entity);
    int completeVerification(KbOutline entity);

    int updateCoverage(KbOutline entity);

    int deleteById(Long id);

    long countNodes(Long id);
    List<String> selectTextbookVersions();
    long countCatalogReferences(Long id);
    long countNodeCatalogReferences(Long id);
}
