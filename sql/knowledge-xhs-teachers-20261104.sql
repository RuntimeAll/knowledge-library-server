-- PRD-018: user explicitly requested independent teacher profiles and Li account binding.
-- Append migration v2. Existing v1 DDL and captured channel evidence remain immutable.
CREATE TABLE kb_xhs_teacher (
  teacher_key VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
  teacher_name VARCHAR(128) NOT NULL,
  created_at DATETIME(6) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE kb_xhs_teacher_account (
  account_key VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
  teacher_key VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  linked_at DATETIME(6) NOT NULL,
  evidence TEXT NOT NULL,
  KEY idx_xhs_teacher_accounts (teacher_key,account_key),
  CONSTRAINT fk_xhs_owner_teacher FOREIGN KEY (teacher_key) REFERENCES kb_xhs_teacher(teacher_key),
  CONSTRAINT fk_xhs_owner_account FOREIGN KEY (account_key) REFERENCES kb_xhs_account(account_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
