-- PRD-015-03: additive main deliverables. No old product IDs/files/history are modified.
CREATE TABLE IF NOT EXISTS kb_product_work (
 id VARCHAR(64) PRIMARY KEY, origin_key VARCHAR(128) NOT NULL,
 main_root_id BIGINT NOT NULL, title VARCHAR(300) NOT NULL, subject VARCHAR(40),
 resource_type VARCHAR(40) NOT NULL DEFAULT 'UNKNOWN', state VARCHAR(24) NOT NULL,
 current_version_id VARCHAR(64), row_version BIGINT NOT NULL DEFAULT 1,
 create_by VARCHAR(64) NOT NULL, created_at BIGINT NOT NULL, updated_at BIGINT NOT NULL,
 UNIQUE KEY uk_product_work_origin(origin_key), UNIQUE KEY uk_product_work_root(main_root_id),
 KEY ix_product_work_current(state,updated_at,id),
 CONSTRAINT fk_product_work_root FOREIGN KEY(main_root_id) REFERENCES kb_product(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS kb_product_work_version (
 id VARCHAR(64) PRIMARY KEY, work_id VARCHAR(64) NOT NULL, version_no INT NOT NULL,
 operation_key VARCHAR(128) NOT NULL, request_hash CHAR(64) NOT NULL,
 main_product_id BIGINT NOT NULL, state VARCHAR(24) NOT NULL, note VARCHAR(2000),
 create_by VARCHAR(64) NOT NULL, created_at BIGINT NOT NULL,
 UNIQUE KEY uk_product_work_version(work_id,version_no), UNIQUE KEY uk_product_work_version_key(work_id,operation_key),
 CONSTRAINT fk_product_work_version_work FOREIGN KEY(work_id) REFERENCES kb_product_work(id),
 CONSTRAINT fk_product_work_version_main FOREIGN KEY(main_product_id) REFERENCES kb_product(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS kb_product_work_member (
 id VARCHAR(64) PRIMARY KEY, version_id VARCHAR(64) NOT NULL, product_id BIGINT NOT NULL,
 role VARCHAR(32) NOT NULL, answer_for_id VARCHAR(64), page_count INT,
 UNIQUE KEY uk_product_work_member(version_id,product_id), KEY ix_product_work_member_product(product_id),
 CONSTRAINT fk_product_work_member_version FOREIGN KEY(version_id) REFERENCES kb_product_work_version(id),
 CONSTRAINT fk_product_work_member_product FOREIGN KEY(product_id) REFERENCES kb_product(id),
 CONSTRAINT fk_product_work_member_answer FOREIGN KEY(answer_for_id) REFERENCES kb_product_work_member(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS kb_product_work_relation (
 id VARCHAR(64) PRIMARY KEY, work_id VARCHAR(64) NOT NULL, related_work_id VARCHAR(64) NOT NULL,
 relation_type VARCHAR(24) NOT NULL, base_version_id VARCHAR(64),
 operation_key VARCHAR(128) NOT NULL, request_hash CHAR(64) NOT NULL, note VARCHAR(2000),
 create_by VARCHAR(64) NOT NULL, created_at BIGINT NOT NULL,
 UNIQUE KEY uk_product_work_relation_key(work_id,operation_key),
 UNIQUE KEY uk_product_work_relation(work_id,related_work_id,relation_type), KEY ix_product_work_relation_reverse(related_work_id),
 CONSTRAINT fk_product_work_relation_from FOREIGN KEY(work_id) REFERENCES kb_product_work(id),
 CONSTRAINT fk_product_work_relation_to FOREIGN KEY(related_work_id) REFERENCES kb_product_work(id),
 CONSTRAINT fk_product_work_relation_base FOREIGN KEY(base_version_id) REFERENCES kb_product_work_version(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
