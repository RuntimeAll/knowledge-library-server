package com.ruoyi.knowledge.mapper;

import com.ruoyi.knowledge.domain.KbDerivation;
import com.ruoyi.knowledge.domain.KbQuestion;
import com.ruoyi.knowledge.domain.KbQuestionKp;
import com.ruoyi.knowledge.dto.KbQuestionQuery;

import org.apache.ibatis.annotations.Param;

import java.util.List;

public interface KbQuestionMapper {
    KbQuestion selectById(Long id);

    KbQuestion lockById(Long id);

    List<KbQuestion> lockDeliveryQuestions(@Param("ids") List<Long> ids);

    List<KbQuestion.ChapterName> selectChapterNames(@Param("id") Long id, @Param("version") Long version,
                                                   @Param("revisionId") Long revisionId,
                                                   @Param("productChapterInference") boolean productChapterInference);

    List<KbQuestion> selectList(KbQuestionQuery query);

    List<Long> selectTeacherPageIds(KbQuestionQuery query);

    List<KbQuestion> selectTeacherPageBodies(@Param("ids") List<Long> ids);

    List<Long> selectOutlineSubtree(@Param("nodeId") Long nodeId, @Param("outlineId") Long outlineId);

    int insert(KbQuestion entity);

    int update(KbQuestion entity);

    int updateDifficultyMetadata(KbQuestion entity);

    int deleteById(Long id);

    List<Long> selectKpIds(Long id);

    List<KbQuestionKp> selectKpsForQuestions(@Param("ids") List<Long> ids);

    List<Long> selectAssetIds(Long id);
    List<com.ruoyi.knowledge.review.ReviewModels.QuestionAsset> selectAssetsForQuestions(@Param("ids") List<Long> ids);

    int deleteKps(Long id);

    int deleteAssets(Long id);

    int insertKp(@Param("id") Long id, @Param("kpId") Long kpId);

    int insertAsset(@Param("id") Long id, @Param("assetId") Long assetId);

    long countReferences(Long id);

    boolean isRealExam(Long id);
    List<String> examRegionCodes(String code);

    int deleteIncomingDerivations(Long id);

    int insertDerivation(KbDerivation derivation);

    List<KbDerivation> selectParents(Long id);
    List<KbDerivation> parentsForQuestions(@Param("ids") List<Long> ids);

    List<KbDerivation> selectChildren(Long id);
}
