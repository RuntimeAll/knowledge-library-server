-- PRD-108-02.001 · 四道门禁结构增量
-- 按编号、元数据和锁执行，见 tools/development/prd108_v2_schema.py。
-- 适用于空开发基线和 01 试迁副本。数据库名称由开发执行器确认。

-- column kb_question normalized_stem_text mediumtext YES
ALTER TABLE kb_question ADD COLUMN normalized_stem_text MEDIUMTEXT NULL
  COMMENT '由题面派生的纯题干索引文本';

-- column kb_question methods_json json YES
ALTER TABLE kb_question ADD COLUMN methods_json JSON NULL
  COMMENT '有序解题方法，含主辅角色';

-- column kb_question goal_types_json json YES
ALTER TABLE kb_question ADD COLUMN goal_types_json JSON NULL
  COMMENT '所求类别数组';

-- check kb_question chk_v2_question_methods
ALTER TABLE kb_question ADD CONSTRAINT chk_v2_question_methods
  CHECK (methods_json IS NULL OR JSON_SCHEMA_VALID(
    '{"type":"array","items":{"type":"object","required":["name"],"additionalProperties":false,"properties":{"name":{"type":"string","minLength":1},"role":{"enum":["MAIN","AUX"]}}}}',
    methods_json
  ));

-- check kb_question chk_v2_question_goals
ALTER TABLE kb_question ADD CONSTRAINT chk_v2_question_goals
  CHECK (goal_types_json IS NULL OR JSON_SCHEMA_VALID(
    '{"type":"array","uniqueItems":true,"items":{"type":"string","minLength":1}}',
    goal_types_json
  ));

-- fulltext kb_question ft_kb_question_normalized_stem normalized_stem_text
ALTER TABLE kb_question ADD FULLTEXT KEY ft_kb_question_normalized_stem (normalized_stem_text)
  WITH PARSER ngram;

-- column kb_question difficulty_coefficient text YES
ALTER TABLE kb_question ADD COLUMN difficulty_coefficient TEXT NULL
  COMMENT '原始难度系数 0 到 1，以十进制文本保留来源精度';

-- check kb_question chk_question_difficulty_coefficient
ALTER TABLE kb_question ADD CONSTRAINT chk_question_difficulty_coefficient
  CHECK (difficulty_coefficient IS NULL OR
    difficulty_coefficient REGEXP '^(0|1([.]0+)?|0[.][0-9]+|[1-9]([.][0-9]+)?[Ee]-[1-9][0-9]*)$');

-- column kb_question v2_record_json json YES
ALTER TABLE kb_question ADD COLUMN v2_record_json JSON NULL
  COMMENT '题元契约原始结构';

-- column kb_question_source v2_part_scores_json json YES
ALTER TABLE kb_question_source ADD COLUMN v2_part_scores_json JSON NULL
  COMMENT '来源卷的小问分项分值';

-- widen kb_question_source score decimal(7,2) YES decimal(5,1)
ALTER TABLE kb_question_source MODIFY COLUMN score DECIMAL(7,2) NULL
  COMMENT '来源卷的本题分值';

-- column kb_material v2_structure_version int YES
ALTER TABLE kb_material ADD COLUMN v2_structure_version INT NULL
  COMMENT '当前组合结构版本';

-- column kb_material v2_structure_json json YES
ALTER TABLE kb_material ADD COLUMN v2_structure_json JSON NULL
  COMMENT '当前组合节点、题位及分值';

-- column kb_experience_version v2_definition_json json YES
ALTER TABLE kb_experience_version ADD COLUMN v2_definition_json JSON NULL
  COMMENT '模板契约有效定义';

-- table kb_material_version
CREATE TABLE kb_material_version (
  id BIGINT NOT NULL AUTO_INCREMENT COMMENT '版本回执编号',
  material_id BIGINT NOT NULL COMMENT '组合编号',
  structure_version INT NOT NULL COMMENT '组合结构版本',
  structure_json JSON NOT NULL COMMENT '组合版本快照',
  created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '版本归档时间',
  PRIMARY KEY (material_id, structure_version),
  UNIQUE KEY uk_kb_material_version_id (id),
  CONSTRAINT fk_kb_material_version_material FOREIGN KEY (material_id)
    REFERENCES kb_material (id),
  CONSTRAINT chk_kb_material_version_positive CHECK (structure_version > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='组合结构版本';
