-- Nullable so existing approval facts match without backfill.
ALTER TABLE kb_outline ADD COLUMN review_stamp JSON NULL
    COMMENT 'Approval fact preserved when verifying an existing textbook without changing its scope';
