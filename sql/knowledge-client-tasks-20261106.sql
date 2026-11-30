-- PRD-100 U20: additive database-authoritative phone tasks. No historical data is modified.
CREATE TABLE IF NOT EXISTS kb_client_work_order (
 id VARCHAR(64) PRIMARY KEY, owner_user_id VARCHAR(32) NOT NULL, owner_username VARCHAR(64) NOT NULL,
 task_type VARCHAR(32) NOT NULL, display_title VARCHAR(160) NOT NULL, state VARCHAR(32) NOT NULL,
 current_submission_id VARCHAR(64) NOT NULL, current_execution_id VARCHAR(64) NOT NULL,
 revision INT NOT NULL, row_version BIGINT NOT NULL DEFAULT 1, stage_message VARCHAR(1000) NOT NULL DEFAULT '',
 created_at BIGINT NOT NULL, updated_at BIGINT NOT NULL,
 KEY ix_client_owner_time(owner_user_id,updated_at,id), KEY ix_client_owner_state(owner_user_id,state,updated_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS kb_client_submission (
 id VARCHAR(64) PRIMARY KEY, work_order_id VARCHAR(64) NOT NULL, owner_user_id VARCHAR(32) NOT NULL,
 revision INT NOT NULL, operation_key VARCHAR(128) NOT NULL, request_hash CHAR(64) NOT NULL,
 input_hash CHAR(64) NOT NULL, config_json JSON NOT NULL, template_snapshot_json JSON NOT NULL,
 layout_version_id BIGINT NULL, created_at BIGINT NOT NULL,
 UNIQUE KEY uk_client_submission_key(owner_user_id,operation_key),
 UNIQUE KEY uk_client_revision(work_order_id,revision),
 CONSTRAINT fk_client_submission_work FOREIGN KEY(work_order_id) REFERENCES kb_client_work_order(id),
 CONSTRAINT fk_client_submission_template FOREIGN KEY(layout_version_id) REFERENCES kb_experience_version(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS kb_client_input_asset (
 submission_id VARCHAR(64) NOT NULL, asset_id BIGINT NOT NULL, seq INT NOT NULL,
 PRIMARY KEY(submission_id,seq), KEY ix_client_input_asset(asset_id),
 CONSTRAINT fk_client_input_submission FOREIGN KEY(submission_id) REFERENCES kb_client_submission(id),
 CONSTRAINT fk_client_input_asset FOREIGN KEY(asset_id) REFERENCES kb_asset(asset_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS kb_client_execution (
 id VARCHAR(64) PRIMARY KEY, submission_id VARCHAR(64) NOT NULL, work_order_id VARCHAR(64) NOT NULL,
 state VARCHAR(32) NOT NULL, executor_id VARCHAR(128), lease_token_hash CHAR(64), epoch BIGINT NOT NULL DEFAULT 1,
 lease_until BIGINT NOT NULL DEFAULT 0, last_sequence BIGINT NOT NULL DEFAULT 0,
 created_at BIGINT NOT NULL, updated_at BIGINT NOT NULL,
 UNIQUE KEY uk_client_execution_submission(submission_id), KEY ix_client_execution_queue(state,created_at,id),
 CONSTRAINT fk_client_execution_submission FOREIGN KEY(submission_id) REFERENCES kb_client_submission(id),
 CONSTRAINT fk_client_execution_work FOREIGN KEY(work_order_id) REFERENCES kb_client_work_order(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS kb_client_execution_event (
 id VARCHAR(64) PRIMARY KEY, execution_id VARCHAR(64) NOT NULL, epoch BIGINT NOT NULL,
 event_key VARCHAR(128) NOT NULL, sequence BIGINT NOT NULL, payload_hash CHAR(64) NOT NULL,
 payload_json JSON NOT NULL, decision VARCHAR(24) NOT NULL, result_id VARCHAR(64), received_at BIGINT NOT NULL,
 UNIQUE KEY uk_client_event_key(execution_id,epoch,event_key), UNIQUE KEY uk_client_event_sequence(execution_id,epoch,sequence),
 CONSTRAINT fk_client_event_execution FOREIGN KEY(execution_id) REFERENCES kb_client_execution(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS kb_client_result_set (
 id VARCHAR(64) PRIMARY KEY, work_order_id VARCHAR(64) NOT NULL, submission_id VARCHAR(64) NOT NULL,
 execution_id VARCHAR(64) NOT NULL, result_version INT NOT NULL, summary_json JSON NOT NULL,
 knowledge_receipt_json JSON NOT NULL, created_at BIGINT NOT NULL,
 UNIQUE KEY uk_client_result_execution(execution_id), UNIQUE KEY uk_client_result_version(work_order_id,result_version),
 CONSTRAINT fk_client_result_work FOREIGN KEY(work_order_id) REFERENCES kb_client_work_order(id),
 CONSTRAINT fk_client_result_submission FOREIGN KEY(submission_id) REFERENCES kb_client_submission(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS kb_client_result_file (
 id VARCHAR(64) PRIMARY KEY, result_set_id VARCHAR(64) NOT NULL, sheet_id VARCHAR(128) NOT NULL,
 copy_index INT NOT NULL, role VARCHAR(16) NOT NULL, product_id BIGINT NOT NULL, asset_id BIGINT NOT NULL,
 file_name VARCHAR(500) NOT NULL, content_type VARCHAR(160) NOT NULL, sha256 CHAR(64) NOT NULL,
 file_size BIGINT NOT NULL, page_count INT NULL,
 UNIQUE KEY uk_client_result_role(result_set_id,role), KEY ix_client_result_asset(asset_id),
 CONSTRAINT fk_client_file_result FOREIGN KEY(result_set_id) REFERENCES kb_client_result_set(id),
 CONSTRAINT fk_client_file_product FOREIGN KEY(product_id) REFERENCES kb_product(id),
 CONSTRAINT fk_client_file_asset FOREIGN KEY(asset_id) REFERENCES kb_asset(asset_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS kb_client_knowledge_ref (
 id VARCHAR(64) PRIMARY KEY, result_set_id VARCHAR(64) NOT NULL, question_id BIGINT NULL, source_id BIGINT NULL,
 UNIQUE KEY uk_client_result_question(result_set_id,question_id), UNIQUE KEY uk_client_result_source(result_set_id,source_id),
 CONSTRAINT fk_client_knowledge_result FOREIGN KEY(result_set_id) REFERENCES kb_client_result_set(id),
 CONSTRAINT fk_client_knowledge_question FOREIGN KEY(question_id) REFERENCES kb_question(id),
 CONSTRAINT fk_client_knowledge_source FOREIGN KEY(source_id) REFERENCES kb_source(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
