-- NO.153 / PRD-109-02: source remains the versioned V2 record. No question rows are reassigned.
-- Use non-blocking DDL and run the statements independently after inspecting schema metadata.
ALTER TABLE kb_question
  ADD COLUMN difficulty_level TINYINT UNSIGNED GENERATED ALWAYS AS (
    CASE WHEN JSON_TYPE(JSON_EXTRACT(v2_record_json, '$.metadata.difficultyLevel')) = 'INTEGER'
      AND JSON_UNQUOTE(JSON_EXTRACT(v2_record_json, '$.metadata.difficultyLevel')) IN ('1','2','3','4','5')
      AND CAST(JSON_UNQUOTE(JSON_EXTRACT(v2_record_json, '$.metadata.difficultySource')) AS BINARY)
        IN ('SOURCE_LEVEL','SOURCE_COEFFICIENT','AUTHOR_ESTIMATE','MANUAL')
    THEN CAST(JSON_UNQUOTE(JSON_EXTRACT(v2_record_json, '$.metadata.difficultyLevel')) AS UNSIGNED)
    END
  ) VIRTUAL COMMENT '五档难度，自 1 容易至 5 困难',
  ADD COLUMN difficulty_level_source VARCHAR(24) GENERATED ALWAYS AS (
    CASE WHEN difficulty_level IS NOT NULL
    THEN JSON_UNQUOTE(JSON_EXTRACT(v2_record_json, '$.metadata.difficultySource'))
    END
  ) VIRTUAL COMMENT '五档定档来源',
  ALGORITHM=INPLACE, LOCK=NONE;

ALTER TABLE kb_question ADD KEY idx_kb_question_difficulty_level (difficulty_level),
  ALGORITHM=INPLACE, LOCK=NONE;
