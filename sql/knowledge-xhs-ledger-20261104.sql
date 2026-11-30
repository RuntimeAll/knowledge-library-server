-- PRD-018: user authorized SQL ledger and ingestion into existing cloud MySQL on 2026-11-04.
-- Append-only channel evidence. Does not change kb_publication/kb_product business state.
-- Money uses integer CNY cents; timestamps are UTC. Local keys are not platform IDs.
CREATE TABLE kb_xhs_schema (
  version_key VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
  ddl_sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  applied_at DATETIME(6) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE kb_xhs_account (
  account_key VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
  platform_account_id VARCHAR(128) NOT NULL,
  nickname VARCHAR(255) NOT NULL,
  created_at DATETIME(6) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE kb_xhs_batch (
  batch_key CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
  account_key VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  source_root TEXT NOT NULL,
  source_manifest LONGTEXT NOT NULL,
  imported_at DATETIME(6) NOT NULL,
  CONSTRAINT fk_xhs_batch_account FOREIGN KEY (account_key) REFERENCES kb_xhs_account(account_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE kb_xhs_entity (
  entity_key CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
  account_key VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  kind VARCHAR(16) NOT NULL,
  local_key VARCHAR(128) NOT NULL,
  platform_id VARCHAR(128) NULL,
  identity_status VARCHAR(64) NOT NULL,
  created_at DATETIME(6) NOT NULL,
  UNIQUE KEY uk_xhs_entity_local (account_key,kind,local_key),
  UNIQUE KEY uk_xhs_entity_platform (account_key,kind,platform_id),
  CONSTRAINT ck_xhs_entity_kind CHECK (kind IN ('NOTE','PRODUCT')),
  CONSTRAINT fk_xhs_entity_account FOREIGN KEY (account_key) REFERENCES kb_xhs_account(account_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE kb_xhs_snapshot (
  snapshot_key CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
  batch_key CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  entity_key CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  captured_at DATETIME(6) NOT NULL,
  title VARCHAR(512) NOT NULL,
  body LONGTEXT NULL,
  visibility VARCHAR(16) NULL,
  note_url TEXT NULL,
  price_minor BIGINT NULL,
  currency VARCHAR(8) NULL,
  delivery_url TEXT NULL,
  extraction_code VARCHAR(64) NULL,
  delivery_instructions LONGTEXT NULL,
  delivery_access_status VARCHAR(64) NULL,
  source_path TEXT NOT NULL,
  source_sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  raw_json LONGTEXT NOT NULL,
  UNIQUE KEY uk_xhs_snapshot_batch_entity (batch_key,entity_key),
  KEY idx_xhs_snapshot_time (entity_key,captured_at,snapshot_key),
  CONSTRAINT ck_xhs_price CHECK (price_minor IS NULL OR price_minor>=0),
  CONSTRAINT fk_xhs_snapshot_batch FOREIGN KEY (batch_key) REFERENCES kb_xhs_batch(batch_key),
  CONSTRAINT fk_xhs_snapshot_entity FOREIGN KEY (entity_key) REFERENCES kb_xhs_entity(entity_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE kb_xhs_note_product (
  note_snapshot_key CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  product_entity_key CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  PRIMARY KEY(note_snapshot_key,product_entity_key),
  CONSTRAINT fk_xhs_link_note FOREIGN KEY (note_snapshot_key) REFERENCES kb_xhs_snapshot(snapshot_key),
  CONSTRAINT fk_xhs_link_product FOREIGN KEY (product_entity_key) REFERENCES kb_xhs_entity(entity_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE kb_xhs_image (
  snapshot_key CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  sort_order INT NOT NULL,
  local_path TEXT NOT NULL,
  sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  byte_size BIGINT NOT NULL,
  width INT NOT NULL,
  height INT NOT NULL,
  image_role VARCHAR(64) NOT NULL,
  PRIMARY KEY(snapshot_key,sort_order),
  CONSTRAINT ck_xhs_image_size CHECK (sort_order>0 AND byte_size>0 AND width>0 AND height>0),
  CONSTRAINT fk_xhs_image_snapshot FOREIGN KEY (snapshot_key) REFERENCES kb_xhs_snapshot(snapshot_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE kb_xhs_metric (
  metric_key CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
  account_key VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  batch_key CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  entity_key CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
  snapshot_key CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
  metric_code VARCHAR(64) NOT NULL,
  raw_label VARCHAR(255) NOT NULL,
  raw_value TEXT NULL,
  value_integer BIGINT NULL,
  unit VARCHAR(16) NOT NULL,
  scope VARCHAR(32) NOT NULL,
  period_start DATETIME(6) NULL,
  period_end DATETIME(6) NULL,
  captured_at DATETIME(6) NOT NULL,
  availability VARCHAR(32) NOT NULL,
  definition_note TEXT NOT NULL,
  evidence_json LONGTEXT NOT NULL,
  KEY idx_xhs_metric_latest (entity_key,metric_code,captured_at,metric_key),
  CONSTRAINT ck_xhs_metric_scope CHECK (scope IN ('CUMULATIVE','PERIOD','BALANCE','UNSPECIFIED')),
  CONSTRAINT ck_xhs_metric_value CHECK ((availability='CAPTURED' AND value_integer IS NOT NULL) OR (availability='UNKNOWN' AND value_integer IS NULL)),
  CONSTRAINT fk_xhs_metric_account FOREIGN KEY (account_key) REFERENCES kb_xhs_account(account_key),
  CONSTRAINT fk_xhs_metric_batch FOREIGN KEY (batch_key) REFERENCES kb_xhs_batch(batch_key),
  CONSTRAINT fk_xhs_metric_entity FOREIGN KEY (entity_key) REFERENCES kb_xhs_entity(entity_key),
  CONSTRAINT fk_xhs_metric_snapshot FOREIGN KEY (snapshot_key) REFERENCES kb_xhs_snapshot(snapshot_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE kb_xhs_binding (
  binding_key CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
  entity_key CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  publication_id BIGINT NULL,
  product_id BIGINT NULL,
  verified_at DATETIME(6) NOT NULL,
  evidence TEXT NOT NULL,
  CONSTRAINT ck_xhs_binding_target CHECK ((publication_id IS NOT NULL AND product_id IS NULL) OR (publication_id IS NULL AND product_id IS NOT NULL)),
  CONSTRAINT fk_xhs_binding_entity FOREIGN KEY (entity_key) REFERENCES kb_xhs_entity(entity_key),
  CONSTRAINT fk_xhs_binding_publication FOREIGN KEY (publication_id) REFERENCES kb_publication(id),
  CONSTRAINT fk_xhs_binding_product FOREIGN KEY (product_id) REFERENCES kb_product(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE kb_xhs_issue (
  issue_key CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
  batch_key CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  issue_type VARCHAR(64) NOT NULL,
  raw_json LONGTEXT NOT NULL,
  CONSTRAINT fk_xhs_issue_batch FOREIGN KEY (batch_key) REFERENCES kb_xhs_batch(batch_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
