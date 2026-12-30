package com.ruoyi.knowledge.growth;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.review.KbQualityWrite;
import com.ruoyi.knowledge.review.TeachingAuthorizations;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Separate from intake. The catalogue never returns personal questions or private solutions. */
@Service
public class GrowthReview {
    private final JdbcTemplate db;
    private final TeachingAuthorizations auth;
    private final GrowthDefinitions definitions;
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final List<String> BASIS = List.of("positive", "boundary", "nearest",
            "distinction", "placement", "reasoning", "review");
    public GrowthReview(DataSource source, TeachingAuthorizations auth, GrowthDefinitions definitions) {
        this.db=new JdbcTemplate(source);
        this.db.setQueryTimeout(6);
        this.auth=auth;
        this.definitions=definitions;
    }

    @Transactional(readOnly=true, timeout=8)
    public Map<String, Object> catalogue(String subject) {
        if (!List.of("MATH", "SCIENCE").contains(subject)) throw new ServiceException("学科无效", 400);
        return Map.of("subject",subject,
            "points",db.queryForList("""
                SELECT id,row_version AS ver,name,LEFT(description,360) AS details,grade_hint AS grade
                  FROM kb_kp WHERE subject=? ORDER BY id
                """, subject),
            "books",db.queryForList("""
                SELECT id,row_version AS ver,title,grade,term,LEFT(description,720) AS details
                  FROM kb_outline WHERE subject=? AND status='CONFIRMED' ORDER BY id
                """,subject),
            "nodes",db.queryForList("""
                SELECT n.id,n.row_version AS ver,n.title,n.parent_id AS parent,n.outline_id AS book
                  FROM kb_outline_node n JOIN kb_outline o ON o.id=n.outline_id
                 WHERE o.subject=? AND o.status='CONFIRMED' ORDER BY n.id
                """,subject),
            "links",db.queryForList("""
                SELECT r.kp_id AS point,r.node_id AS node FROM kb_outline_node_kp r
                  JOIN kb_kp k ON k.id=r.kp_id WHERE k.subject=? ORDER BY r.kp_id,r.node_id
                """,subject),
            "methods",db.queryForList("""
                SELECT m.id,m.method_code AS code,m.status AS state,d.definition_version AS ver,
                       d.review_status AS status,d.name,d.applies_when AS applies,d.reasoning,d.boundary_note AS boundaryNote
                  FROM kb_method m JOIN kb_method_revision d ON d.method_id=m.id
                 WHERE m.subject=? ORDER BY m.id,d.definition_version DESC
                """,subject),
            "aliases",db.queryForList("""
                SELECT 'point' AS kind,kp_id AS target,original_text AS word,status FROM kb_kp_alias WHERE subject=?
                UNION ALL
                SELECT 'method',method_id,original_text,status FROM kb_method_alias WHERE subject=?
                """,subject,subject));
    }

    static void validate(JsonNode item) {
        JsonNode basis=item.path("basis");
        for (String key : BASIS) {
            String text=basis.path(key).asString("").strip();
            if (!basis.path(key).isString() || text.length()<4 || text.length()>900) {
                throw new ServiceException("审核依据不全",400);
            }
        }
        if (!"APPROVE".equals(item.path("decision").asString(""))
                || !item.path("independent").asBoolean(false) || !item.path("diagnosable").asBoolean(false)
                || !item.path("distinct").asBoolean(false) || !item.path("checkedHistory").asBoolean(false)
                || basis.get("positive").equals(basis.get("boundary"))
                || !item.path("request").isObject()) {
            throw new ServiceException("定义仍需复核",409);
        }
    }

    @KbQualityWrite
    public GrowthDefinitions.Result apply(JsonNode body) {
        var operator=auth.operator();
        var item=GrowthPermit.verify(body,"definition");
        validate(item);
        var request=JSON.treeToValue(item.get("request"),GrowthDefinitions.Request.class);
        return definitions.resolve(request,operator.name(),"growth-independent-v1",item.get("evidenceRef").asString());
    }
}
