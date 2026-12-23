-- PRD-114-02 / NO.227. Public questions only. Requires PRD-109-02.
-- Apply to the verified schema under a short metadata lock timeout.
-- Existing names must pass a structural comparison before any retry.
-- This script never backfills data. Old readers can ignore these tables.

CREATE TABLE IF NOT EXISTS kb_method (
  id BIGINT NOT NULL AUTO_INCREMENT,
  method_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  subject VARCHAR(40) NOT NULL,
  parent_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
  status VARCHAR(12) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'DRAFT',
  row_version BIGINT NOT NULL DEFAULT 1,
  create_by VARCHAR(64) NOT NULL,
  create_time DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uq_method_code (method_code),
  KEY idx_method_tree (subject, parent_code, status),
  FOREIGN KEY (parent_code) REFERENCES kb_method(method_code),
  CHECK (parent_code IS NULL OR parent_code <> method_code),
  CHECK (TRIM(method_code) <> '' AND TRIM(subject) <> ''),
  CHECK (status IN ('DRAFT','ACTIVE','RETIRED')),
  CHECK (row_version > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

-- Definitions are append-only. Select the most recent verified definition
-- for a current lookup. Historical solutions retain their exact version.
CREATE TABLE IF NOT EXISTS kb_method_revision (
  method_id BIGINT NOT NULL,
  definition_version INT UNSIGNED NOT NULL,
  name VARCHAR(160) NOT NULL,
  applies_when TEXT NOT NULL,
  reasoning TEXT NOT NULL,
  prerequisites TEXT NULL,
  boundary_note TEXT NULL,
  evidence_ref TEXT NOT NULL,
  review_status VARCHAR(12) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'PENDING',
  create_by VARCHAR(64) NOT NULL,
  create_time DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (method_id, definition_version),
  KEY idx_method_name (name, review_status),
  FOREIGN KEY (method_id) REFERENCES kb_method(id),
  CHECK (definition_version > 0),
  CHECK (TRIM(name) <> '' AND TRIM(applies_when) <> '' AND TRIM(reasoning) <> ''),
  CHECK (TRIM(evidence_ref) <> ''),
  CHECK (review_status IN ('PENDING','VERIFIED','REJECTED','WITHDRAWN'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

-- Normalization preserves negation and operators. One phrase can have several targets.
CREATE TABLE IF NOT EXISTS kb_kp_alias (
  id BIGINT NOT NULL AUTO_INCREMENT,
  kp_id BIGINT NOT NULL,
  subject VARCHAR(40) NOT NULL,
  original_text VARCHAR(255) NOT NULL,
  normalized_text VARCHAR(255) NOT NULL,
  alias_kind VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  scope_key VARCHAR(160) NOT NULL DEFAULT '',
  evidence_ref TEXT NOT NULL,
  status VARCHAR(12) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'PENDING',
  create_by VARCHAR(64) NOT NULL,
  create_time DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uq_kp_alias (subject, normalized_text, alias_kind, scope_key, kp_id),
  KEY idx_kp_alias_target (kp_id, status),
  FOREIGN KEY (kp_id) REFERENCES kb_kp(id),
  CHECK (TRIM(subject) <> '' AND TRIM(original_text) <> '' AND TRIM(normalized_text) <> ''),
  CHECK (alias_kind IN ('SPOKEN','TEXTBOOK','OLD_NAME','OLD_CODE')),
  CHECK (alias_kind <> 'OLD_CODE' OR TRIM(scope_key) <> ''),
  CHECK (TRIM(evidence_ref) <> ''),
  CHECK (status IN ('PENDING','VERIFIED','RETIRED','REJECTED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

-- Normalization preserves negation and operators. One phrase can have several targets.
CREATE TABLE IF NOT EXISTS kb_method_alias (
  id BIGINT NOT NULL AUTO_INCREMENT,
  method_id BIGINT NOT NULL,
  subject VARCHAR(40) NOT NULL,
  original_text VARCHAR(255) NOT NULL,
  normalized_text VARCHAR(255) NOT NULL,
  alias_kind VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  scope_key VARCHAR(160) NOT NULL DEFAULT '',
  evidence_ref TEXT NOT NULL,
  status VARCHAR(12) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'PENDING',
  create_by VARCHAR(64) NOT NULL,
  create_time DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uq_method_alias (subject, normalized_text, alias_kind, scope_key, method_id),
  KEY idx_method_alias_target (method_id, status),
  FOREIGN KEY (method_id) REFERENCES kb_method(id),
  CHECK (TRIM(subject) <> '' AND TRIM(original_text) <> '' AND TRIM(normalized_text) <> ''),
  CHECK (alias_kind IN ('SPOKEN','TEXTBOOK','OLD_NAME','OLD_CODE')),
  CHECK (alias_kind <> 'OLD_CODE' OR TRIM(scope_key) <> ''),
  CHECK (TRIM(evidence_ref) <> ''),
  CHECK (status IN ('PENDING','VERIFIED','RETIRED','REJECTED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

-- Validate part_key against the immutable revision snapshot, never the mutable part table.
CREATE TABLE IF NOT EXISTS kb_question_part_kp (
  revision_id BIGINT NOT NULL,
  part_key VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  kp_id BIGINT NOT NULL,
  role VARCHAR(9) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  primary_slot TINYINT GENERATED ALWAYS AS (CASE WHEN role='PRIMARY' THEN 1 END) VIRTUAL,
  evidence_ref TEXT NOT NULL,
  create_by VARCHAR(64) NOT NULL,
  create_time DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (revision_id, part_key, kp_id),
  UNIQUE KEY uq_part_kp_primary (revision_id, part_key, primary_slot),
  KEY idx_part_kp_reverse (kp_id, role, revision_id, part_key),
  FOREIGN KEY (revision_id) REFERENCES kb_question_content_revision(id),
  FOREIGN KEY (kp_id) REFERENCES kb_kp(id),
  CHECK (TRIM(part_key) <> '' AND TRIM(evidence_ref) <> ''),
  CHECK (role IN ('PRIMARY','SECONDARY'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

-- Empty part_key always means the whole question. No rows for ordinary questions.
CREATE TABLE IF NOT EXISTS kb_question_selection (
  revision_id BIGINT NOT NULL,
  part_key VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT '',
  scenario_note TEXT NULL,
  evidence_ref TEXT NOT NULL,
  status VARCHAR(12) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'PENDING',
  create_by VARCHAR(64) NOT NULL,
  create_time DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (revision_id, part_key),
  FOREIGN KEY (revision_id) REFERENCES kb_question_content_revision(id),
  CHECK (OCTET_LENGTH(part_key)=OCTET_LENGTH(TRIM(part_key))),
  CHECK (TRIM(evidence_ref) <> ''),
  CHECK (status IN ('PENDING','SELECTED','RETIRED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

-- solution_key identifies a reasoning path within the given question scope.
-- Mutating the explanation creates another version, not a second path.
CREATE TABLE IF NOT EXISTS kb_question_solution (
  id BIGINT NOT NULL AUTO_INCREMENT,
  revision_id BIGINT NOT NULL,
  part_key VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT '',
  solution_key VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  solution_version INT UNSIGNED NOT NULL,
  steps_json JSON NOT NULL,
  conclusion TEXT NOT NULL,
  evidence_ref TEXT NOT NULL,
  review_status VARCHAR(12) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'PENDING',
  review_ref TEXT NULL,
  create_by VARCHAR(64) NOT NULL,
  create_time DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uq_solution_scope (revision_id, part_key, solution_key, solution_version),
  FOREIGN KEY (revision_id) REFERENCES kb_question_content_revision(id),
  CHECK (OCTET_LENGTH(part_key)=OCTET_LENGTH(TRIM(part_key))),
  CHECK (TRIM(solution_key) <> '' AND solution_version > 0),
  CHECK (JSON_TYPE(steps_json)='ARRAY' AND JSON_LENGTH(steps_json)>0),
  CHECK (TRIM(conclusion) <> '' AND TRIM(evidence_ref) <> ''),
  CHECK (review_status IN ('PENDING','VERIFIED','CONFLICT','REJECTED','WITHDRAWN')),
  CHECK (review_status <> 'VERIFIED' OR (review_ref IS NOT NULL AND TRIM(review_ref) <> ''))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

-- solution_revision_id points to one immutable version row, not the logical path.
CREATE TABLE IF NOT EXISTS kb_question_solution_method (
  solution_revision_id BIGINT NOT NULL,
  seq INT UNSIGNED NOT NULL,
  method_id BIGINT NOT NULL,
  definition_version INT UNSIGNED NOT NULL,
  role VARCHAR(4) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  step_ref VARCHAR(160) NOT NULL,
  PRIMARY KEY (solution_revision_id, seq),
  UNIQUE KEY uq_solution_method (solution_revision_id, method_id, step_ref),
  KEY idx_solution_method_rev (method_id, definition_version, role, solution_revision_id),
  FOREIGN KEY (solution_revision_id) REFERENCES kb_question_solution(id),
  FOREIGN KEY (method_id, definition_version) REFERENCES kb_method_revision(method_id, definition_version),
  CHECK (seq > 0 AND TRIM(step_ref) <> ''),
  CHECK (role IN ('MAIN','AUX'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

-- Rebuildable public search projection. No answers, personal data, files or student attempts.
-- source_version is a revision, or a verified legacy snapshot digest. A worker must
-- match that value, text_hash, model_version and its generation on completion.
CREATE TABLE IF NOT EXISTS kb_search_document (
  id BIGINT NOT NULL AUTO_INCREMENT,
  object_kind VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  object_id BIGINT NOT NULL,
  part_key VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT '',
  source_version VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  search_text MEDIUMTEXT NOT NULL,
  text_hash BINARY(32) NOT NULL,
  model_version VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  generation BIGINT UNSIGNED NOT NULL DEFAULT 1,
  state VARCHAR(12) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'PENDING',
  embedding MEDIUMBLOB NULL,
  batch_key VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
  retry_at DATETIME(3) NULL,
  last_error_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uq_search_object (object_kind, object_id, part_key),
  KEY idx_search_pending (state, retry_at, id),
  KEY idx_search_batch (batch_key, state),
  KEY idx_search_reuse (model_version, text_hash, state),
  FULLTEXT KEY ft_search_text (search_text) WITH PARSER ngram,
  CHECK (object_kind IN ('QUESTION','KP','METHOD') AND object_id > 0),
  CHECK (OCTET_LENGTH(part_key)=OCTET_LENGTH(TRIM(part_key))),
  CHECK (object_kind='QUESTION' OR part_key=''),
  CHECK (TRIM(source_version) <> '' AND TRIM(model_version) <> '' AND generation > 0),
  CHECK (state IN ('PENDING','RUNNING','READY','FAILED','NO_TEXT','RETIRED')),
  CHECK ((state='READY' AND embedding IS NOT NULL AND OCTET_LENGTH(embedding)>0)
      OR (state<>'READY' AND embedding IS NULL)),
  CHECK (state='RETIRED' OR (state='NO_TEXT')=(TRIM(search_text)=''))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
