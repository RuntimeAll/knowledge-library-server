-- Additive. Apply with kb_product_work and kb_asset in the current knowledge database.
CREATE TABLE IF NOT EXISTS kb_courseware_folder (
 id VARCHAR(64) NOT NULL PRIMARY KEY,
 parent_id VARCHAR(64),
 name VARCHAR(120) NOT NULL,
 sort_order INT NOT NULL DEFAULT 0,
 outline_node_id BIGINT,
 created_at BIGINT NOT NULL,
 UNIQUE KEY uk_courseware_child(parent_id,name),
 KEY ix_courseware_order(sort_order,name),
 CONSTRAINT fk_courseware_parent FOREIGN KEY(parent_id) REFERENCES kb_courseware_folder(id),
 CONSTRAINT fk_courseware_outline FOREIGN KEY(outline_node_id) REFERENCES kb_outline_node(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS kb_courseware (
 work_id VARCHAR(64) NOT NULL PRIMARY KEY,
 folder_id VARCHAR(64),
 asset_id BIGINT NOT NULL,
 online_url VARCHAR(1024),
 cover_asset_id BIGINT,
 keywords VARCHAR(1000) NOT NULL DEFAULT '',
 legacy_path VARCHAR(700) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin,
 is_public TINYINT(1) NOT NULL DEFAULT 0,
 updated_at BIGINT NOT NULL,
 UNIQUE KEY uk_courseware_legacy(legacy_path),
 KEY ix_courseware_public(is_public,updated_at,work_id),
 KEY ix_courseware_folder(folder_id,updated_at,work_id),
 CONSTRAINT fk_courseware_work FOREIGN KEY(work_id) REFERENCES kb_product_work(id),
 CONSTRAINT fk_courseware_folder FOREIGN KEY(folder_id) REFERENCES kb_courseware_folder(id),
 CONSTRAINT fk_courseware_asset FOREIGN KEY(asset_id) REFERENCES kb_asset(asset_id),
 CONSTRAINT fk_courseware_cover FOREIGN KEY(cover_asset_id) REFERENCES kb_asset(asset_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
