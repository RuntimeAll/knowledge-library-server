package com.ruoyi.knowledge.mapper;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

public interface PersonalLayoutMapper {
    record Row(long id, String title, String sha256, byte[] content) {}

    @Select("""
        SELECT id,title,content_sha256 AS sha256,html_bytes AS content
        FROM kb_personal_layout WHERE owner_id=#{owner} AND source_key=#{sourceKey}
        """)
    Row read(@Param("owner") long owner, @Param("sourceKey") String key);

    @Insert("""
        INSERT INTO kb_personal_layout(owner_id,source_key,title,content_sha256,html_bytes)
        VALUES(#{owner},#{sourceKey},#{title},#{sha},#{body})
        ON DUPLICATE KEY UPDATE id=id
        """)
    void put(@Param("owner") long owner, @Param("sourceKey") String key,
             @Param("title") String title, @Param("sha") String sha, @Param("body") byte[] body);
}
