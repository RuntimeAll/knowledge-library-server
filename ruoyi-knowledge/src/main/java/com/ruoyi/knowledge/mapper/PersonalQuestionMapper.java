package com.ruoyi.knowledge.mapper;

import com.ruoyi.knowledge.domain.KbQuestion;
import com.ruoyi.knowledge.personalquestion.PersonalQuestionModels.AssetRef;
import com.ruoyi.knowledge.personalquestion.PersonalQuestionModels.ChapterName;
import com.ruoyi.knowledge.personalquestion.PersonalQuestionModels.Content;
import com.ruoyi.knowledge.personalquestion.PersonalQuestionModels.CopyRow;
import com.ruoyi.knowledge.personalquestion.PersonalQuestionModels.FavoriteRow;
import com.ruoyi.knowledge.personalquestion.PersonalQuestionModels.SnapshotRow;
import com.ruoyi.knowledge.personalquestion.PersonalQuestionModels.Origin;
import java.util.List;
import org.apache.ibatis.annotations.Param;

public interface PersonalQuestionMapper {
    List<CopyRow> copies(@Param("owner") long owner, @Param("q") String keyword,
            @Param("subject") String subject, @Param("type") String questionType,
            @Param("relationshipIssue") String relationshipIssue);

    List<CopyRow> copiesByIds(@Param("owner") long owner, @Param("ids") List<Long> ids);

    CopyRow copy(@Param("owner") long owner, @Param("id") long id);

    CopyRow lockCopy(@Param("owner") long owner, @Param("id") long id);

    CopyRow copyBySource(@Param("owner") long owner, @Param("source") long sourceQuestionId);

    CopyRow lockCopyBySource(@Param("owner") long owner, @Param("source") long sourceQuestionId);

    Long lockPublicVersion(@Param("source") long source);

    SnapshotRow copySnapshot(@Param("owner") long owner, @Param("id") long id);

    List<ChapterName> copyChapterNames(@Param("owner") long owner, @Param("id") long id);

    Origin intakeOrigin(@Param("owner") long owner, @Param("key") String key);

    void bindOrigin(@Param("owner") long owner, @Param("origin") Origin origin);

    List<SnapshotRow> activeSnapshots(@Param("owner") long owner, @Param("ids") List<Long> ids);

    List<Origin> originalSources(@Param("owner") long owner, @Param("digest") String digest,
            @Param("copyId") Long copyId);

    List<Origin> directSources(@Param("owner") long owner, @Param("id") long id);

    int relocateSource(@Param("owner") long owner, @Param("key") String key, @Param("old") long oldId,
            @Param("id") long id, @Param("version") long version, @Param("revision") long revision);

    boolean hasDerived(@Param("owner") long owner, @Param("id") long id);

    void insertDirect(@Param("owner") long owner, @Param("hash") String hash, @Param("content") Content content,
            @Param("subject") String subject, @Param("type") String type);

    CopyRow lockDirect(@Param("owner") long owner, @Param("hash") String hash);

    void updateDirectHash(@Param("owner") long owner, @Param("id") long id, @Param("hash") String hash);

    void insertCopy(@Param("owner") long owner, @Param("source") KbQuestion source);

    int updateCopy(@Param("owner") long owner, @Param("id") long id, @Param("version") long rowVersion,
            @Param("content") Content content);

    int touchCopy(@Param("owner") long owner, @Param("id") long id, @Param("version") long rowVersion);

    int deleteCopy(@Param("owner") long owner, @Param("id") long id, @Param("version") long rowVersion);

    List<AssetRef> copyAssets(@Param("owner") long owner, @Param("ids") List<Long> ids);

    boolean hasCopyAsset(@Param("owner") long owner, @Param("id") long id, @Param("asset") long assetId);

    void insertCopyAssets(@Param("id") long id, @Param("assets") List<Long> assetIds);

    List<FavoriteRow> favorites(@Param("owner") long owner, @Param("q") String keyword,
            @Param("subject") String subject, @Param("type") String questionType,
            @Param("approvalJson") String approvalJson,
            @Param("misiaiPublicationEnabled") boolean misiaiPublicationEnabled);

    List<Long> favoriteStatus(@Param("owner") long owner, @Param("ids") List<Long> ids);

    void insertFavorite(@Param("owner") long owner, @Param("source") long sourceQuestionId);

    void deleteFavorite(@Param("owner") long owner, @Param("source") long sourceQuestionId);
}
