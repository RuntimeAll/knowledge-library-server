-- Additive product taxonomy and owner-only cross-device defaults. Preserve old dictionary codes and frozen snapshots.
CREATE TABLE IF NOT EXISTS kb_client_preference (
 user_id BIGINT NOT NULL PRIMARY KEY, subject VARCHAR(40), textbook_version VARCHAR(40), grade VARCHAR(4), term VARCHAR(10),
 row_version BIGINT NOT NULL DEFAULT 0, updated_at BIGINT NOT NULL DEFAULT 0
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
UPDATE sys_dict_data SET dict_label='练习' WHERE dict_type='kb_resource_type' AND dict_value='WORKSHEET';
UPDATE sys_dict_data SET dict_label='其他' WHERE dict_type='kb_resource_type' AND dict_value='OTHER';
INSERT INTO sys_dict_data(dict_sort,dict_label,dict_value,dict_type,list_class,is_default,status,create_by,create_time) SELECT 14,'专项练习','SPECIAL_PRACTICE','kb_resource_type','default','N','0','admin',NOW() WHERE NOT EXISTS(SELECT 1 FROM sys_dict_data WHERE dict_type='kb_resource_type' AND dict_value='SPECIAL_PRACTICE');
INSERT INTO sys_dict_data(dict_sort,dict_label,dict_value,dict_type,list_class,is_default,status,create_by,create_time) SELECT 15,'每日打卡','DAILY_PRACTICE','kb_resource_type','default','N','0','admin',NOW() WHERE NOT EXISTS(SELECT 1 FROM sys_dict_data WHERE dict_type='kb_resource_type' AND dict_value='DAILY_PRACTICE');
INSERT INTO sys_dict_data(dict_sort,dict_label,dict_value,dict_type,list_class,is_default,status,create_by,create_time) SELECT 16,'举一反三','VARIANT_PRACTICE','kb_resource_type','default','N','0','admin',NOW() WHERE NOT EXISTS(SELECT 1 FROM sys_dict_data WHERE dict_type='kb_resource_type' AND dict_value='VARIANT_PRACTICE');
