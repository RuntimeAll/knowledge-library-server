package com.ruoyi.knowledge.personalquestion;

import static com.ruoyi.knowledge.personalquestion.PersonalTeachingRecord.conflict;

import com.ruoyi.knowledge.personalquestion.PersonalQuestionModels.CopyRow;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

/** Private projection only. Never creates, approves or alters a shared definition. */
@Repository
public class PersonalTeachingRepository {
    private final JdbcTemplate db;

    public PersonalTeachingRepository(DataSource source) {
        db = new JdbcTemplate(source);
        db.setQueryTimeout(5);
    }

    record Target(long kp, String kpName, long kpVersion, long node, String nodeName, long nodeVersion,
                  long outline, String outlineName, long outlineVersion,
                  long method, String code, String name, int definition) {
        boolean matches(PersonalTeachingRecord request) {
            return request.kp() == kp && request.kpVersion() == kpVersion
                    && request.node() == node && request.nodeVersion() == nodeVersion
                    && request.outline() == outline && request.outlineVersion() == outlineVersion
                    && request.method() == method && request.code().equals(code)
                    && request.definition() == definition;
        }
    }

    private static final String CURRENT = """
            SELECT k.id,k.name,k.row_version,n.id,n.title,n.row_version,o.id,o.title,o.row_version,
                   m.id,m.method_code,d.name,d.definition_version
              FROM kb_kp k
              JOIN kb_outline_node_kp nk ON nk.kp_id=k.id
              JOIN kb_outline_node n ON n.id=nk.node_id
              JOIN kb_kp_outline ko ON ko.outline_id=n.outline_id AND ko.kp_id=k.id
              JOIN kb_outline o ON o.id=n.outline_id AND o.status='CONFIRMED'
                      AND o.catalog_kind='TEXTBOOK' AND o.subject=k.subject
              JOIN kb_method m ON m.subject=k.subject AND m.status='ACTIVE'
              JOIN kb_method_revision d ON d.method_id=m.id AND d.review_status='VERIFIED'
                      AND d.definition_version=(SELECT MAX(v.definition_version)
                          FROM kb_method_revision v WHERE v.method_id=m.id)
              JOIN kb_method_outline_node pos ON pos.method_id=m.id
                      AND pos.definition_version=d.definition_version
                      AND pos.node_id=n.id AND pos.node_version=n.row_version
                      AND pos.outline_id=o.id AND pos.outline_version=o.row_version
                      AND (pos.kp_id IS NULL OR EXISTS (
                          SELECT 1 FROM kb_outline_node_kp x JOIN kb_kp p2 ON p2.id=x.kp_id
                          WHERE x.node_id=pos.node_id AND x.kp_id=pos.kp_id
                            AND p2.row_version=pos.kp_version AND p2.subject=o.subject))
            """;

    private static Target target(ResultSet rs, int index) throws SQLException {
        return new Target(rs.getLong(1), rs.getString(2), rs.getLong(3), rs.getLong(4),
                rs.getString(5), rs.getLong(6), rs.getLong(7), rs.getString(8), rs.getLong(9),
                rs.getLong(10), rs.getString(11), rs.getString(12), rs.getInt(13));
    }

    Target confirm(String subject, PersonalTeachingRecord request) {
        var matches = db.query(CURRENT + """
                 WHERE k.subject=? AND k.id=? AND n.id=? AND m.id=? FOR SHARE
                """, PersonalTeachingRepository::target, subject, request.kp(), request.node(), request.method());
        if (matches.size() != 1 || !matches.get(0).matches(request)) throw conflict();
        return matches.get(0);
    }

    Target current(long owner, CopyRow row) {
        var matches = db.query(CURRENT + """
                JOIN kb_question_content_kp a ON a.kp_id=k.id AND a.role='PRIMARY'
                JOIN kb_question_content_chapter b ON b.outline_node_id=n.id
                    AND b.content_id=a.content_id AND b.role='PRIMARY'
                JOIN kb_question_content_method t ON t.content_id=a.content_id AND t.role='MAIN'
                    AND t.method_code=m.method_code AND BINARY t.name=BINARY d.name
                JOIN kb_question_content c ON c.id=a.content_id
                JOIN kb_personal_question_copy p ON p.id=c.personal_question_id AND p.subject=k.subject
                WHERE p.owner_id=? AND p.id=? AND c.current_revision_id=?
                """, PersonalTeachingRepository::target, owner, row.id(), row.contentRevisionId());
        return matches.size() == 1 ? matches.get(0) : null;
    }

    /** Scope is revision + part, so a replay never moves a solution onto another edition. */
    void record(long revision, PersonalTeachingRecord request, List<PersonalTeachingRecord.Body> parts) {
        for (var part : parts) {
            var keys = new GeneratedKeyHolder();
            int written = db.update(conn -> {
                var stmt = conn.prepareStatement("""
                        INSERT INTO kb_question_solution
                        (revision_id,part_key,solution_key,solution_version,steps_json,conclusion,
                         evidence_ref,review_status,review_ref,create_by)
                        VALUES (?,?,'feishu-teaching',1,JSON_ARRAY(JSON_OBJECT('key','s1','text',?)),
                                ?,?,'VERIFIED',JSON_OBJECT('reference',?,'actorId',?,'decision','VERIFIED','at',?),?)
                        """, new String[]{"id"});
                stmt.setLong(1, revision);
                stmt.setString(2, part.part());
                stmt.setString(3, part.reasoning());
                stmt.setString(4, part.answer());
                stmt.setString(5, request.evidence());
                stmt.setString(6, request.review());
                stmt.setString(7, PersonalTeachingRecord.REVIEWER);
                stmt.setString(8, Instant.now().toString());
                stmt.setString(9, "feishu-owner-" + request.owner());
                return stmt;
            }, keys);
            if (written != 1 || keys.getKey() == null) throw conflict();
            if (db.update("""
                    INSERT INTO kb_question_solution_method
                        (solution_revision_id,seq,method_id,definition_version,role,step_ref)
                    VALUES (?,1,?,?,'MAIN','s1')
                    """, keys.getKey().longValue(), request.method(), request.definition()) != 1) throw conflict();
        }
    }

    List<String> verifiedParts(long revision, Target method, String evidence, String review) {
        return db.queryForList("""
                SELECT s.part_key FROM kb_question_solution s
                  JOIN kb_question_solution_method m ON m.solution_revision_id=s.id AND m.role='MAIN'
                 WHERE s.revision_id=? AND m.method_id=? AND m.definition_version=?
                   AND s.solution_key='feishu-teaching' AND s.review_status='VERIFIED'
                   AND s.evidence_ref=? AND JSON_UNQUOTE(JSON_EXTRACT(s.review_ref,'$.reference'))=?
                   AND JSON_UNQUOTE(JSON_EXTRACT(s.review_ref,'$.actorId'))=?
                   AND NOT EXISTS (SELECT 1 FROM kb_question_solution v WHERE v.revision_id=s.revision_id
                       AND v.part_key=s.part_key AND v.solution_key=s.solution_key
                       AND v.solution_version>s.solution_version)
                """, String.class, revision, method.method(), method.definition(), evidence, review,
                PersonalTeachingRecord.REVIEWER);
    }
}
