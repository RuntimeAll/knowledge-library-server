-- PRD-108 display names. Dictionary identities, availability, and catalogue records are retained.
START TRANSACTION;
UPDATE sys_dict_data SET dict_label = '空白卷' WHERE dict_type = 'kb_audience_role' AND dict_value = 'STUDENT';
UPDATE sys_dict_data SET dict_label = '解析卷' WHERE dict_type = 'kb_audience_role' AND dict_value = 'INLINE_ANSWER';
UPDATE sys_dict_data SET dict_label = '独立答案页' WHERE dict_type = 'kb_audience_role' AND dict_value = 'ANSWER_ONLY';
UPDATE sys_dict_data SET dict_label = '教师用资料' WHERE dict_type = 'kb_audience_role' AND dict_value = 'TEACHER';
UPDATE sys_dict_data SET dict_label = '外部收录' WHERE dict_type = 'kb_origin_kind' AND dict_value = 'COLLECTED';
COMMIT;
