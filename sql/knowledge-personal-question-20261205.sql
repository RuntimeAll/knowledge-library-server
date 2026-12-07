-- PRD-112-03. Add private copy and favorite relations without changing public question data.
CREATE TABLE IF NOT EXISTS kb_personal_question_copy (
    id BIGINT NOT NULL AUTO_INCREMENT,
    owner_id BIGINT NOT NULL,
    source_question_id BIGINT NOT NULL,
    source_row_version BIGINT NOT NULL,
    row_version BIGINT NOT NULL DEFAULT 0,
    title VARCHAR(300) NOT NULL,
    subject VARCHAR(40) DEFAULT NULL,
    question_type VARCHAR(40) DEFAULT NULL,
    stem_html MEDIUMTEXT NOT NULL,
    stem_text MEDIUMTEXT NOT NULL,
    answer_html MEDIUMTEXT DEFAULT NULL,
    analysis_html MEDIUMTEXT DEFAULT NULL,
    create_time DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    update_time DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_personal_copy_owner_source (owner_id, source_question_id),
    KEY idx_personal_copy_owner_updated (owner_id, update_time, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='本人持有的题面副本';

CREATE TABLE IF NOT EXISTS kb_personal_question_favorite (
    owner_id BIGINT NOT NULL,
    source_question_id BIGINT NOT NULL,
    create_time DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (owner_id, source_question_id),
    KEY idx_personal_favorite_owner_created (owner_id, create_time, source_question_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='本人收藏的公共题引用';

CREATE TABLE IF NOT EXISTS kb_personal_question_copy_asset (
    copy_id BIGINT NOT NULL,
    asset_id BIGINT NOT NULL,
    PRIMARY KEY (copy_id, asset_id),
    KEY idx_personal_copy_asset (asset_id),
    CONSTRAINT fk_personal_copy_asset_copy FOREIGN KEY (copy_id) REFERENCES kb_personal_question_copy(id) ON DELETE CASCADE,
    CONSTRAINT fk_personal_copy_asset_asset FOREIGN KEY (asset_id) REFERENCES kb_asset(asset_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='副本创建时的题图引用';
