-- PRD-109-02 / NO.153. Install after V2 extensions and personal question identity.
-- All tables start empty. No existing question rows, revisions or relationships are updated.

CREATE TABLE IF NOT EXISTS kb_question_content (
  id BIGINT NOT NULL AUTO_INCREMENT,
  public_question_id BIGINT NULL,
  personal_question_id BIGINT NULL,
  difficulty_level TINYINT UNSIGNED NULL,
  difficulty_source VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NULL,
  context_type VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
  content_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
  current_revision_id BIGINT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uq_kb_content_public (public_question_id),
  UNIQUE KEY uq_kb_content_personal (personal_question_id),
  KEY idx_kb_content_context (context_type, id),
  KEY idx_kb_content_difficulty (difficulty_level, difficulty_source, id),
  FOREIGN KEY (public_question_id) REFERENCES kb_question(id) ON DELETE CASCADE,
  FOREIGN KEY (personal_question_id) REFERENCES kb_personal_question_copy(id) ON DELETE CASCADE,
  CHECK ((public_question_id IS NULL) <> (personal_question_id IS NULL)),
  CHECK ((difficulty_level IS NULL) = (difficulty_source IS NULL)),
  CHECK (difficulty_level IS NULL OR difficulty_level BETWEEN 1 AND 5),
  CHECK (difficulty_source IS NULL OR difficulty_source IN ('SOURCE_LEVEL','SOURCE_COEFFICIENT','AUTHOR_ESTIMATE','MANUAL'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS kb_question_content_kp (
  content_id BIGINT NOT NULL,
  kp_id BIGINT NOT NULL,
  seq INT UNSIGNED NOT NULL,
  role VARCHAR(9) CHARACTER SET ascii COLLATE ascii_bin NULL,
  primary_slot TINYINT GENERATED ALWAYS AS (CASE WHEN role='PRIMARY' THEN 1 END) VIRTUAL,
  PRIMARY KEY (content_id, kp_id),
  UNIQUE KEY uq_kb_content_kp_primary (content_id, primary_slot),
  UNIQUE KEY uq_kb_content_kp_seq (content_id, seq),
  KEY idx_kb_content_kp_reverse (kp_id, role, content_id),
  FOREIGN KEY (content_id) REFERENCES kb_question_content(id) ON DELETE CASCADE,
  FOREIGN KEY (kp_id) REFERENCES kb_kp(id),
  CHECK (role IS NULL OR role IN ('PRIMARY','SECONDARY'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS kb_question_content_chapter (
  content_id BIGINT NOT NULL,
  outline_node_id BIGINT NOT NULL,
  seq INT UNSIGNED NOT NULL,
  role VARCHAR(9) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  primary_slot TINYINT GENERATED ALWAYS AS (CASE WHEN role='PRIMARY' THEN 1 END) VIRTUAL,
  PRIMARY KEY (content_id, outline_node_id),
  UNIQUE KEY uq_kb_content_chapter_primary (content_id, primary_slot),
  UNIQUE KEY uq_kb_content_chapter_seq (content_id, seq),
  KEY idx_kb_content_chapter_reverse (outline_node_id, content_id),
  FOREIGN KEY (content_id) REFERENCES kb_question_content(id) ON DELETE CASCADE,
  FOREIGN KEY (outline_node_id) REFERENCES kb_outline_node(id),
  CHECK (role IN ('PRIMARY','SECONDARY'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS kb_question_content_method (
  content_id BIGINT NOT NULL,
  seq INT UNSIGNED NOT NULL,
  name TEXT NOT NULL,
  method_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
  role VARCHAR(4) CHARACTER SET ascii COLLATE ascii_bin NULL,
  PRIMARY KEY (content_id, seq),
  KEY idx_kb_content_method_reverse (method_code, content_id),
  FOREIGN KEY (content_id) REFERENCES kb_question_content(id) ON DELETE CASCADE,
  CHECK (role IS NULL OR role IN ('MAIN','AUX'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS kb_question_content_goal (
  content_id BIGINT NOT NULL,
  seq INT UNSIGNED NOT NULL,
  goal_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
  goal_value TEXT NOT NULL,
  PRIMARY KEY (content_id, seq),
  UNIQUE KEY uq_kb_content_goal (content_id, goal_code),
  KEY idx_kb_content_goal_reverse (goal_code, content_id),
  FOREIGN KEY (content_id) REFERENCES kb_question_content(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS kb_question_content_part (
  content_id BIGINT NOT NULL,
  part_key VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  seq INT UNSIGNED NOT NULL,
  question_type VARCHAR(40) NOT NULL,
  stem_text MEDIUMTEXT NOT NULL,
  stem_html MEDIUMTEXT NOT NULL,
  answer_html MEDIUMTEXT NULL,
  analysis_html MEDIUMTEXT NULL,
  PRIMARY KEY (content_id, part_key),
  UNIQUE KEY uq_kb_content_part_seq (content_id, seq),
  FOREIGN KEY (content_id) REFERENCES kb_question_content(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS kb_question_content_option (
  content_id BIGINT NOT NULL,
  part_key VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
  owner_key VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin GENERATED ALWAYS AS (COALESCE(part_key,'')) STORED,
  option_key CHAR(1) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  seq INT UNSIGNED NOT NULL,
  option_text MEDIUMTEXT NULL,
  option_html MEDIUMTEXT NULL,
  UNIQUE KEY uq_kb_content_option_key (content_id, owner_key, option_key),
  UNIQUE KEY uq_kb_content_option_seq (content_id, owner_key, seq),
  FOREIGN KEY (content_id) REFERENCES kb_question_content(id) ON DELETE CASCADE,
  FOREIGN KEY (content_id, part_key) REFERENCES kb_question_content_part(content_id, part_key),
  CHECK (part_key IS NULL OR part_key <> '')
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS kb_question_content_asset (
  content_id BIGINT NOT NULL,
  asset_id BIGINT NOT NULL,
  PRIMARY KEY (content_id, asset_id),
  KEY idx_kb_content_asset_reverse (asset_id, content_id),
  FOREIGN KEY (content_id) REFERENCES kb_question_content(id) ON DELETE CASCADE,
  FOREIGN KEY (asset_id) REFERENCES kb_asset(asset_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS kb_question_content_revision (
  id BIGINT NOT NULL AUTO_INCREMENT,
  content_id BIGINT NOT NULL,
  observed_row_version BIGINT NOT NULL,
  content_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  stem_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  -- Keep the original serialized number tokens, including exact difficulty coefficients.
  snapshot_json LONGTEXT CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL CHECK (JSON_VALID(snapshot_json)),
  create_by VARCHAR(64) NOT NULL,
  create_time DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uq_kb_content_revision_version (content_id, observed_row_version),
  FOREIGN KEY (content_id) REFERENCES kb_question_content(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS kb_question_content_revision_asset (
  revision_id BIGINT NOT NULL,
  asset_id BIGINT NOT NULL,
  PRIMARY KEY (revision_id, asset_id),
  KEY idx_kb_content_revision_asset (asset_id, revision_id),
  FOREIGN KEY (revision_id) REFERENCES kb_question_content_revision(id) ON DELETE CASCADE,
  FOREIGN KEY (asset_id) REFERENCES kb_asset(asset_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
