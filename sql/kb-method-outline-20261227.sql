-- NO.229. Rebuildable teaching evidence. Old readers are unaffected.
-- This migration creates one empty table. Require schema inspection before retry.
CREATE TABLE kb_method_outline_node (
  method_id BIGINT NOT NULL,
  definition_version INT UNSIGNED NOT NULL,
  node_id BIGINT NOT NULL,
  outline_id BIGINT NOT NULL,
  node_version BIGINT NOT NULL,
  outline_version BIGINT NOT NULL,
  kp_id BIGINT NULL,
  kp_version BIGINT NULL,
  evidence VARCHAR(255) NOT NULL,
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (method_id, definition_version, node_id),
  KEY ix_method_node (node_id, method_id),
  KEY ix_method_book (outline_id, method_id),
  CONSTRAINT fk_mo_definition FOREIGN KEY (method_id, definition_version)
    REFERENCES kb_method_revision(method_id, definition_version) ON DELETE CASCADE,
  CONSTRAINT fk_mo_node FOREIGN KEY (node_id) REFERENCES kb_outline_node(id) ON DELETE CASCADE,
  CONSTRAINT ck_mo_evidence CHECK ((kp_id IS NULL) = (kp_version IS NULL) AND TRIM(evidence) <> '')
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;
