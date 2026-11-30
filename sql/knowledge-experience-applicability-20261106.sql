-- PRD-100 U20 additive version-level task/exercise applicability.
-- Published legacy definitions/hashes are unchanged. No existing version is labelled automatically.
CREATE TABLE IF NOT EXISTS kb_experience_version_applicability (
  version_id BIGINT NOT NULL,
  task_type VARCHAR(32) NOT NULL,
  exercise_type_code VARCHAR(64) NOT NULL,
  PRIMARY KEY (version_id,task_type,exercise_type_code),
  KEY ix_kb_experience_applicability (task_type,exercise_type_code,version_id),
  CONSTRAINT fk_kb_experience_applicability_version
    FOREIGN KEY(version_id) REFERENCES kb_experience_version(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
