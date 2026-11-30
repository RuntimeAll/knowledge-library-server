-- PRD-102 additive user preference data, preserving old scalar columns and versions.
ALTER TABLE kb_client_preference ADD COLUMN workspace_preferences_json JSON NULL;
