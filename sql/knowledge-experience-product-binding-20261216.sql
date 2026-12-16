-- 管理员维护的模板成品关系，保留既有生成及成品快照。
CREATE TABLE IF NOT EXISTS kb_experience_product_binding (
    experience_id BIGINT NOT NULL,
    product_id BIGINT NOT NULL,
    template_version_id BIGINT DEFAULT NULL,
    state VARCHAR(16) NOT NULL,
    row_version BIGINT NOT NULL DEFAULT 1,
    create_by VARCHAR(64) NOT NULL,
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_by VARCHAR(64) NOT NULL,
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (experience_id, product_id),
    KEY ix_kb_experience_product_version (template_version_id, state),
    KEY ix_kb_experience_product_product (product_id),
    CONSTRAINT fk_kb_exp_product_exp FOREIGN KEY (experience_id) REFERENCES kb_experience (id),
    CONSTRAINT fk_kb_exp_product_version FOREIGN KEY (template_version_id) REFERENCES kb_experience_version (id),
    CONSTRAINT fk_kb_exp_product_product FOREIGN KEY (product_id) REFERENCES kb_product (id) ON DELETE CASCADE,
    CONSTRAINT ck_kb_exp_product_state CHECK (
        state = 'BOUND' OR (state = 'EXCLUDED' AND template_version_id IS NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='模板与成品的管理关系';
