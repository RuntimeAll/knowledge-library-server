-- PRD-101 v14: terminology and legacy navigation compatibility.
-- PREPARED ONLY. This file has not been run against any database.
-- No schema, API, route, permission, role binding or business record is changed.
-- Run only through a separately authorized migration batch after reviewing the
-- preflight result. Do not replay knowledge.sql / knowledge-layout-experience.sql.

-- 1. Read-only preflight. Expect exactly one C menu for each stable identity.
-- The historical material menu_id is 6210; component + permission are the key.
SELECT menu_id, menu_name AS previous_menu_name, visible AS previous_visible,
       menu_type, component, perms, path, parent_id, order_num, status
FROM sys_menu
WHERE menu_type = 'C'
  AND ((component = 'knowledge/material/index' AND perms = 'knowledge:material:list')
    OR (component = 'knowledge/experience/index' AND perms = 'knowledge:experience:list'))
ORDER BY component, menu_id;

SELECT component, perms, COUNT(*) AS matched_count
FROM sys_menu
WHERE menu_type = 'C'
  AND ((component = 'knowledge/material/index' AND perms = 'knowledge:material:list')
    OR (component = 'knowledge/experience/index' AND perms = 'knowledge:experience:list'))
GROUP BY component, perms;

-- 2. Export and preserve these generated rollback statements BEFORE applying.
-- Preserve the actual previous menu_name and visible values; do not assume
-- historical defaults. Review and execute rollback only as a separate action.
SELECT menu_id,
       CONCAT('UPDATE sys_menu SET menu_name = ', IFNULL(QUOTE(menu_name), 'NULL'),
              ', visible = ', IFNULL(QUOTE(visible), 'NULL'),
              ' WHERE menu_id = ', menu_id,
              ' AND component = ', QUOTE(component),
              ' AND perms = ', QUOTE(perms),
              ' AND menu_type = ''C'';') AS rollback_sql
FROM sys_menu
WHERE menu_type = 'C'
  AND ((component = 'knowledge/material/index' AND perms = 'knowledge:material:list')
    OR (component = 'knowledge/experience/index' AND perms = 'knowledge:experience:list'))
ORDER BY component, menu_id;

-- The template type is a dictionary display label, separate from its stable code.
-- Expect exactly one row. Preserve dict_code, dict_value, status and all settings.
SELECT dict_code, dict_type, dict_value, dict_label AS previous_dict_label, status
FROM sys_dict_data
WHERE dict_type = 'kb_experience_type' AND dict_value = 'LAYOUT';

SELECT COUNT(*) AS matched_count
FROM sys_dict_data
WHERE dict_type = 'kb_experience_type' AND dict_value = 'LAYOUT';

SELECT dict_code,
       CONCAT('UPDATE sys_dict_data SET dict_label = ', IFNULL(QUOTE(dict_label), 'NULL'),
              ' WHERE dict_code = ', dict_code,
              ' AND dict_type = ''kb_experience_type'' AND dict_value = ''LAYOUT'';') AS rollback_sql
FROM sys_dict_data
WHERE dict_type = 'kb_experience_type' AND dict_value = 'LAYOUT';

-- 3. Apply only after preflight is reviewed and rollback output is saved.
-- Each UPDATE also requires exactly one matching identity (ambiguous rows no-op).
START TRANSACTION;

UPDATE sys_menu
SET menu_name = '历史题单', visible = '1'
WHERE menu_type = 'C'
  AND component = 'knowledge/material/index'
  AND perms = 'knowledge:material:list'
  AND (SELECT matched_count FROM (
      SELECT COUNT(*) AS matched_count FROM sys_menu
      WHERE menu_type = 'C'
        AND component = 'knowledge/material/index'
        AND perms = 'knowledge:material:list'
  ) AS material_target) = 1;

UPDATE sys_menu
SET menu_name = '资料模板'
WHERE menu_type = 'C'
  AND component = 'knowledge/experience/index'
  AND perms = 'knowledge:experience:list'
  AND (SELECT matched_count FROM (
      SELECT COUNT(*) AS matched_count FROM sys_menu
      WHERE menu_type = 'C'
        AND component = 'knowledge/experience/index'
        AND perms = 'knowledge:experience:list'
  ) AS experience_target) = 1;

UPDATE sys_dict_data
SET dict_label = '资料模板'
WHERE dict_type = 'kb_experience_type'
  AND dict_value = 'LAYOUT'
  AND (SELECT matched_count FROM (
      SELECT COUNT(*) AS matched_count FROM sys_dict_data
      WHERE dict_type = 'kb_experience_type' AND dict_value = 'LAYOUT'
  ) AS experience_type_target) = 1;

-- Read back before COMMIT. The material route stays available by direct link:
-- visible = 1 means hidden from the RuoYi sidebar, not disabled or deleted.
SELECT menu_id, menu_name, visible, status, menu_type, component, perms, path
FROM sys_menu
WHERE menu_type = 'C'
  AND ((component = 'knowledge/material/index' AND perms = 'knowledge:material:list')
    OR (component = 'knowledge/experience/index' AND perms = 'knowledge:experience:list'))
ORDER BY component, menu_id;

SELECT dict_code, dict_type, dict_value, dict_label, status
FROM sys_dict_data
WHERE dict_type = 'kb_experience_type' AND dict_value = 'LAYOUT';

COMMIT;

-- Rollback: use the exact statements exported in step 2 inside a separately
-- reviewed transaction, then read back the same identities. Never restore from
-- guessed names or visible defaults. No material/product/render/export data,
-- foreign keys, menu children or sys_role_menu rows are removed or rewritten.
