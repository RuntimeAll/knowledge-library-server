-- NO.225: additive MySQL migration. Apply separately, never at application startup.
-- Never register these private objects in kb_asset or the public product catalog.
CREATE TABLE IF NOT EXISTS kb_personal_space (
    space_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    owner_user_id BIGINT NOT NULL UNIQUE,
    last_seq BIGINT NOT NULL DEFAULT 0,
    quota_bytes BIGINT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS kb_personal_record (
    space_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    kind VARCHAR(12) NOT NULL,
    record_id VARCHAR(128) NOT NULL,
    row_version BIGINT NOT NULL,
    changed_seq BIGINT NOT NULL,
    payload JSON NOT NULL,
    PRIMARY KEY(space_id,kind,record_id),
    KEY kb_personal_change(space_id,changed_seq),
    CONSTRAINT kb_personal_record_space FOREIGN KEY (space_id) REFERENCES kb_personal_space(space_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
CREATE TABLE IF NOT EXISTS kb_personal_operation (
    space_id VARCHAR(64) NOT NULL,
    op_id VARCHAR(128) NOT NULL,
    fingerprint CHAR(64) NOT NULL,
    receipt JSON NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY(space_id,op_id),
    CONSTRAINT kb_personal_operation_space FOREIGN KEY (space_id) REFERENCES kb_personal_space(space_id)
) ENGINE=InnoDB DEFAULT CHARSET=ascii COLLATE=ascii_bin;
CREATE TABLE IF NOT EXISTS kb_personal_upload (
    space_id VARCHAR(64) NOT NULL,
    upload_id VARCHAR(64) NOT NULL,
    purpose VARCHAR(10) NOT NULL,
    sha256 CHAR(64) NOT NULL,
    bytes_total BIGINT NOT NULL,
    mime_type VARCHAR(150) NOT NULL,
    bucket_name VARCHAR(128) NOT NULL,
    completed_at DATETIME(3) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY(space_id,upload_id),
    UNIQUE KEY kb_personal_dedup(space_id,purpose,sha256),
    CONSTRAINT kb_personal_upload_space FOREIGN KEY (space_id) REFERENCES kb_personal_space(space_id)
) ENGINE=InnoDB DEFAULT CHARSET=ascii COLLATE=ascii_bin;
CREATE TABLE IF NOT EXISTS kb_personal_part (
    space_id VARCHAR(64) NOT NULL,
    upload_id VARCHAR(64) NOT NULL,
    part_no INT NOT NULL,
    sha256 CHAR(64) NOT NULL,
    object_key VARCHAR(480) NOT NULL,
    version_id VARCHAR(256) NULL,
    PRIMARY KEY(space_id,upload_id,part_no),
    CONSTRAINT kb_personal_part_upload FOREIGN KEY (space_id,upload_id) REFERENCES kb_personal_upload(space_id,upload_id)
) ENGINE=InnoDB DEFAULT CHARSET=ascii COLLATE=ascii_bin;
CREATE TABLE IF NOT EXISTS kb_personal_revision (
    space_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    draft_id VARCHAR(128) NOT NULL,
    revision BIGINT NOT NULL,
    op_id VARCHAR(128) NOT NULL,
    manifest JSON NOT NULL,
    preview_blob_id VARCHAR(64) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY(space_id,draft_id,revision),
    CONSTRAINT kb_personal_revision_space FOREIGN KEY (space_id) REFERENCES kb_personal_space(space_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
CREATE TABLE IF NOT EXISTS kb_personal_ref (
    space_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    upload_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    kind VARCHAR(12) NOT NULL,
    record_id VARCHAR(128) NOT NULL,
    PRIMARY KEY(space_id,upload_id,kind,record_id),
    CONSTRAINT kb_personal_ref_upload FOREIGN KEY (space_id,upload_id) REFERENCES kb_personal_upload(space_id,upload_id),
    CONSTRAINT kb_personal_ref_record FOREIGN KEY (space_id,kind,record_id) REFERENCES kb_personal_record(space_id,kind,record_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
