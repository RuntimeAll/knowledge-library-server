-- Full source editions are not public products. Keep one immutable edition per owner and source key.
CREATE TABLE kb_personal_layout (
    id BIGINT NOT NULL AUTO_INCREMENT,
    owner_id BIGINT NOT NULL,
    source_key CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    title VARCHAR(300) NOT NULL,
    content_sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    html_bytes MEDIUMBLOB NOT NULL,
    create_time DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_personal_layout_source (owner_id, source_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='教师本人整版 HTML 原稿';
