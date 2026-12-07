package com.ruoyi.knowledge.productlibrary.mapper;

import com.ruoyi.knowledge.productlibrary.ProductLibraryRows;
import com.ruoyi.knowledge.productlibrary.ProductLibraryQuery;
import java.util.List;
import org.apache.ibatis.annotations.Param;

public interface ProductLibraryMapper {
    ProductLibraryRows.Work work(String id);
    ProductLibraryRows.Work workByRoot(long rootId);
    ProductLibraryRows.Work lockWork(String id);
    ProductLibraryRows.Work lockWorkByRoot(long rootId);
    ProductLibraryRows.Work currentWork(String id);
    ProductLibraryRows.Version currentVersion(String id);
    List<ProductLibraryRows.Member> currentMembers(@Param("versionIds") List<String> versionIds);
    List<ProductLibraryRows.File> currentFiles(@Param("ids") List<Long> ids);
    ProductLibraryRows.Version version(String id);
    ProductLibraryRows.Version agentArchivedVersion(@Param("mainId") long mainId,
            @Param("key") String key, @Param("actor") String actor);
    long countVersions(String workId);
    List<ProductLibraryRows.Version> versions(@Param("workId") String workId, @Param("offset") long offset, @Param("limit") int limit);
    long countOrigins(ProductLibraryRows.OriginQuery query);
    List<ProductLibraryRows.Origin> origins(ProductLibraryRows.OriginQuery query);
    boolean hasUnverifiedOriginCandidate(ProductLibraryRows.OriginQuery query);
    ProductLibraryRows.Version versionByKey(@Param("workId") String workId, @Param("key") String key);
    List<ProductLibraryRows.Member> members(@Param("versionIds") List<String> versionIds);
    ProductLibraryRows.Member member(@Param("workId") String workId, @Param("memberId") String memberId);
    ProductLibraryRows.CoverSource coverSource(@Param("workId") String workId, @Param("versionId") String versionId);
    List<ProductLibraryRows.File> files(@Param("ids") List<Long> ids);
    List<ProductLibraryRows.QuestionLink> questions(@Param("ids") List<Long> ids);
    void insertWork(ProductLibraryRows.Work row);
    void insertVersion(ProductLibraryRows.Version row);
    void insertMember(ProductLibraryRows.Member row);
    int activate(@Param("workId") String workId, @Param("versionId") String versionId,
            @Param("expected") long expected, @Param("now") long now);
    long count(@Param("q") ProductLibraryQuery query);
    List<ProductLibraryRows.Work> list(@Param("q") ProductLibraryQuery query, @Param("offset") long offset, @Param("limit") int limit);
    List<ProductLibraryRows.Related> related(String workId);
    ProductLibraryRows.Relation relationByKey(@Param("workId") String workId, @Param("key") String key);
    ProductLibraryRows.Relation relation(@Param("workId") String workId, @Param("relatedId") String relatedId, @Param("type") String type);
    void insertRelation(ProductLibraryRows.Relation row);
    String lockGraph();
    Long lockRoot(long rootId);
    List<Long> lockRoots(@Param("ids") List<Long> ids);
    List<ProductLibraryRows.Binding> bindings(@Param("ids") List<Long> ids);
    int attachStandalone(@Param("workId") String workId, @Param("expected") long expected, @Param("now") long now);
    long fileReferences(long productId);
    boolean agentBoundSupplement(long productId);
    List<String> relationIdsForUpdate(String workId);
    int reaches(@Param("from") String from, @Param("target") String target);
    int touch(@Param("workId") String workId, @Param("expected") long expected, @Param("now") long now);
    List<Long> legacyRoots(@Param("after") long after, @Param("limit") int limit);
    List<ProductLibraryRows.File> latestRootFiles(@Param("roots") List<Long> roots);
    List<ProductLibraryRows.File> renderFiles(long jobId);
    ProductLibraryRows.RenderState renderState(long jobId);
    int fixedComposition(@Param("ids") List<Long> ids, @Param("size") int size);
    List<ProductLibraryRows.Work> workForProducts(@Param("ids") List<Long> ids);
}
