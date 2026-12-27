-- Personal teaching records keyed by the authenticated RuoYi owner.
CREATE TABLE IF NOT EXISTS kb_personal_student (
    id BIGINT NOT NULL AUTO_INCREMENT,
    owner_id BIGINT NOT NULL,
    row_version BIGINT NOT NULL DEFAULT 0,
    name VARCHAR(50) NOT NULL,
    grade_no TINYINT UNSIGNED DEFAULT NULL,
    grade_year SMALLINT UNSIGNED DEFAULT NULL,
    subject VARCHAR(40) DEFAULT NULL,
    textbook_version VARCHAR(40) DEFAULT NULL,
    parent_phone VARCHAR(20) DEFAULT NULL,
    color CHAR(7) DEFAULT NULL,
    archived TINYINT(1) NOT NULL DEFAULT 0,
    create_time DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    update_time DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_personal_student_owner_archive (owner_id, archived, update_time, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='教师本人私有学生档案';
