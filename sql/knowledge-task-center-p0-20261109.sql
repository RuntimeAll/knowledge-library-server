-- PRD-101 P0 additive migration. Apply once to an explicitly selected fixture, then record this file hash.
-- Production/cloud execution is NOT authorized by the local P0 implementation.
ALTER TABLE kb_client_work_order
 ADD COLUMN protocol_version VARCHAR(32) NOT NULL DEFAULT 'client-make/v1',
 ADD COLUMN lifecycle_state VARCHAR(32) NULL,
 ADD COLUMN origin VARCHAR(32) NULL,
 ADD COLUMN skill_id VARCHAR(128) NULL,
 ADD COLUMN skill_version VARCHAR(64) NULL,
 ADD COLUMN parent_task_id VARCHAR(64) NULL,
 ADD COLUMN relation_type VARCHAR(24) NULL,
 ADD COLUMN base_result_id VARCHAR(64) NULL,
 ADD COLUMN current_result_id VARCHAR(64) NULL,
 ADD COLUMN termination_reason VARCHAR(32) NULL,
 ADD COLUMN last_action_sequence BIGINT NOT NULL DEFAULT 0,
 ADD COLUMN legacy_system VARCHAR(32) NULL,
 ADD COLUMN legacy_ref VARCHAR(128) NULL,
 MODIFY COLUMN current_execution_id VARCHAR(64) NULL,
 ADD KEY ix_client_owner_lifecycle(owner_user_id,lifecycle_state,updated_at,id),
 ADD KEY ix_client_parent(parent_task_id,id),
 ADD UNIQUE KEY uk_client_legacy(legacy_system,legacy_ref),
 ADD CONSTRAINT fk_client_task_parent FOREIGN KEY(parent_task_id) REFERENCES kb_client_work_order(id);
ALTER TABLE kb_client_submission
 ADD COLUMN based_on_result_id VARCHAR(64) NULL,
 ADD COLUMN feedback_snapshot_json JSON NULL;
ALTER TABLE kb_client_execution
 ADD COLUMN attempt_no INT NULL,
 ADD COLUMN input_hash CHAR(64) NULL,
 ADD COLUMN resolved_input_snapshot_json JSON NULL,
 ADD COLUMN resolved_input_hash CHAR(64) NULL,
 ADD COLUMN resolution_json JSON NULL;
UPDATE kb_client_execution e JOIN
 (SELECT e0.id,ROW_NUMBER() OVER(PARTITION BY e0.work_order_id ORDER BY s.revision,e0.created_at,e0.id) AS n
  FROM kb_client_execution e0 JOIN kb_client_submission s ON s.id=e0.submission_id) ranked ON ranked.id=e.id
 SET e.attempt_no=ranked.n;
ALTER TABLE kb_client_execution MODIFY COLUMN attempt_no INT NOT NULL DEFAULT 1,
 ADD UNIQUE KEY uk_client_execution_attempt(work_order_id,attempt_no);
ALTER TABLE kb_client_result_set
 MODIFY COLUMN execution_id VARCHAR(64) NULL,
 ADD COLUMN manifest_version VARCHAR(32) NULL,
 ADD COLUMN manifest_json JSON NULL,
 ADD COLUMN manifest_hash CHAR(64) NULL;
ALTER TABLE kb_client_result_file
 MODIFY COLUMN role VARCHAR(32) NOT NULL,
 MODIFY COLUMN product_id BIGINT NULL,
 ADD COLUMN seq INT NULL,
 ADD COLUMN answer_for_file_id VARCHAR(64) NULL;
UPDATE kb_client_result_file f JOIN
 (SELECT id,ROW_NUMBER() OVER(PARTITION BY result_set_id ORDER BY CASE role WHEN 'STUDENT' THEN 0 WHEN 'TEACHER' THEN 1 WHEN 'ANSWER' THEN 2 ELSE 3 END,id) AS n FROM kb_client_result_file) ranked ON ranked.id=f.id
 SET f.seq=ranked.n;
ALTER TABLE kb_client_result_file MODIFY COLUMN seq INT NOT NULL,
 DROP INDEX uk_client_result_role,
 ADD UNIQUE KEY uk_client_result_seq(result_set_id,seq),
 ADD CONSTRAINT fk_client_answer_file FOREIGN KEY(answer_for_file_id) REFERENCES kb_client_result_file(id);
CREATE TABLE kb_client_task_action (
 id VARCHAR(64) PRIMARY KEY, work_order_id VARCHAR(64) NOT NULL, sequence BIGINT NOT NULL,
 action_type VARCHAR(32) NOT NULL, actor_kind VARCHAR(16) NOT NULL, actor_id VARCHAR(128) NOT NULL,
 operation_key VARCHAR(128) NOT NULL, request_hash CHAR(64) NOT NULL,
 request_json JSON NOT NULL, response_json JSON NOT NULL, task_version BIGINT NOT NULL,
 from_state VARCHAR(32), to_state VARCHAR(32), submission_id VARCHAR(64), execution_id VARCHAR(64), result_set_id VARCHAR(64),
 created_at BIGINT NOT NULL,
 UNIQUE KEY uk_client_action_key(work_order_id,actor_kind,actor_id,operation_key),
 UNIQUE KEY uk_client_action_sequence(work_order_id,sequence),
 KEY ix_client_action_type(work_order_id,action_type,sequence),
 CONSTRAINT fk_client_action_work FOREIGN KEY(work_order_id) REFERENCES kb_client_work_order(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE kb_client_task_draft (
 id VARCHAR(64) PRIMARY KEY, owner_user_id VARCHAR(32) NOT NULL, state VARCHAR(24) NOT NULL,
 row_version BIGINT NOT NULL DEFAULT 1, create_operation_key VARCHAR(128) NOT NULL,
 create_request_hash CHAR(64) NOT NULL, create_receipt_json JSON NOT NULL, draft_revision INT NOT NULL DEFAULT 1,
 messages_json JSON NOT NULL, request_key VARCHAR(128), request_hash CHAR(64), proposal_json JSON, proposal_hash CHAR(64),
 diagnostic_json JSON, executor_id VARCHAR(128), lease_token_hash CHAR(64),
 epoch BIGINT NOT NULL DEFAULT 1, lease_until BIGINT NOT NULL DEFAULT 0, last_sequence BIGINT NOT NULL DEFAULT 0,
 submitted_task_id VARCHAR(64), created_at BIGINT NOT NULL, updated_at BIGINT NOT NULL,
 UNIQUE KEY uk_client_draft_create(owner_user_id,create_operation_key),
 UNIQUE KEY uk_client_draft_task(submitted_task_id),
 KEY ix_client_draft_owner(owner_user_id,updated_at,id), KEY ix_client_draft_queue(state,created_at,id),
 CONSTRAINT fk_client_draft_task FOREIGN KEY(submitted_task_id) REFERENCES kb_client_work_order(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
