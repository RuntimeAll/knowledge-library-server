package com.ruoyi.knowledge.productlibrary.mapper;

import com.ruoyi.knowledge.productlibrary.ProductLibraryPointModels;
import com.ruoyi.knowledge.productlibrary.ProductLibraryPointQuery;
import java.util.List;
import org.apache.ibatis.annotations.Param;

public interface ProductLibraryPointMapper {
    long count(@Param("q") ProductLibraryPointQuery query);
    List<ProductLibraryPointModels.Row> list(@Param("q") ProductLibraryPointQuery query, @Param("offset") long offset, @Param("limit") int limit);
    List<ProductLibraryPointModels.Ancestor> ancestors(@Param("ids") List<Long> ids);
    List<Long> descendants(long kpId);
}
