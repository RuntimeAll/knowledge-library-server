package com.ruoyi.knowledge.delivery;

import com.ruoyi.knowledge.delivery.DeliveryView.Template;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Keep lookups bounded to one product. Two rows already prove ambiguity. */
@Repository
public class DeliveryBindings {
    private final JdbcTemplate jdbc;

    public DeliveryBindings(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** A publication member cannot be patched through the ordinary private-draft route. */
    boolean hasPublication(long productId) {
        return !jdbc.queryForList("""
                SELECT publication_id FROM kb_publication_product WHERE product_id=? LIMIT 1 FOR UPDATE
                """, Long.class, productId).isEmpty();
    }

    List<Template> forFile(long productId, Long renderJobId) {
        String sql = renderJobId == null ? """
                SELECT b.experience_id, b.template_version_id, v.version_no, v.definition_hash
                  FROM kb_experience_product_binding b
                  LEFT JOIN kb_experience_version v ON v.id=b.template_version_id AND v.experience_id=b.experience_id
                 WHERE b.product_id=? AND b.state='BOUND'
                 LIMIT 2
                """ : """
                SELECT v.experience_id, j.template_version_id, v.version_no, v.definition_hash
                  FROM kb_render_job j JOIN kb_experience_version v ON v.id=j.template_version_id
                 WHERE j.id=?
                """;
        return jdbc.query(sql, (r, index) -> new Template(r.getString("experience_id"),
                r.getString("template_version_id"), r.getObject("version_no", Integer.class),
                r.getString("definition_hash"), null, null, renderJobId == null ? "MANUAL" : "FROZEN"),
                renderJobId == null ? productId : renderJobId);
    }
}
