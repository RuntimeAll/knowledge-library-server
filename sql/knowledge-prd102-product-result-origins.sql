-- PRD-102 nullable projection of the verified work/version already present in a task result.
ALTER TABLE kb_client_result_set
 ADD COLUMN product_work_id VARCHAR(64) NULL,
 ADD COLUMN product_version_id VARCHAR(64) NULL,
 ADD KEY ix_client_result_product_origin (product_work_id, product_version_id, created_at, id);
