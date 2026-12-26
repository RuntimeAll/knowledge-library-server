package com.ruoyi.knowledge.personallibrary.mapper;

import java.util.List;
import org.apache.ibatis.annotations.Param;

/** Each result is either a grouped folder/type counter or a work in the requested window. */
public interface ShelfBrowseMapper {
    final class Entry {
        public String kind, keyId, parentKey, label, subject, resourceType, versionId;
        public int versionNo;
        public long selected, population, product, updatedAt;
    }
    List<Entry> browse(@Param("offset") long offset, @Param("limit") int limit,
                       @Param("terms") List<String> terms, @Param("folder") String folder,
                       @Param("resource") String resource);
}
