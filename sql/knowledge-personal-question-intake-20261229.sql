-- KBM-102. Run once before enabling the private intake endpoint.
-- Existing public copies retain their public source and unique owner/source pair.
ALTER TABLE kb_personal_question_copy
    MODIFY source_question_id BIGINT NULL,
    MODIFY source_row_version BIGINT NULL,
    ADD COLUMN intake_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD UNIQUE KEY uk_personal_copy_owner_intake (owner_id, intake_hash),
    ADD CONSTRAINT ck_personal_copy_origin CHECK (
        (source_question_id IS NOT NULL AND source_row_version IS NOT NULL AND intake_hash IS NULL)
        OR (source_question_id IS NULL AND source_row_version IS NULL AND intake_hash IS NOT NULL)
    );

-- A deleted copy leaves an idempotency tombstone; an old delivery must not recreate it.
CREATE TABLE kb_personal_question_intake (
    owner_id BIGINT NOT NULL,
    source_key VARCHAR(160) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source_ref VARCHAR(1000) NOT NULL,
    request_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    copy_id BIGINT NULL,
    copy_version BIGINT NOT NULL,
    revision_id BIGINT NOT NULL,
    create_time DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (owner_id, source_key),
    KEY idx_personal_intake_copy (copy_id),
    CONSTRAINT fk_personal_intake_copy FOREIGN KEY (copy_id)
        REFERENCES kb_personal_question_copy(id) ON DELETE SET NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='个人题目首次录入及后续复用来源';
