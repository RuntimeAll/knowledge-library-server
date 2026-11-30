-- PRD-108-04 大纲目录覆盖登记。旧记录保持待全册核对。
ALTER TABLE kb_outline
    ADD COLUMN coverage_status VARCHAR(20) NOT NULL DEFAULT 'UNASSESSED' COMMENT '目录覆盖状态',
    ADD COLUMN coverage_note VARCHAR(1000) NULL COMMENT '目录覆盖依据或待补说明',
    ADD COLUMN coverage_version BIGINT NOT NULL DEFAULT 0 COMMENT '覆盖说明并发版本',
    ADD CONSTRAINT chk_kb_outline_coverage_status CHECK (
        BINARY coverage_status IN ('UNASSESSED', 'PARTIAL', 'COMPLETE')
    );
