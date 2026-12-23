package com.ruoyi.knowledge.search.index;

import com.alibaba.fastjson2.JSON;
import org.jsoup.Jsoup;
import org.springframework.jdbc.core.JdbcTemplate;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

final class IndexSource {
    enum Kind {
        QUESTION("kb_question"), KP("kb_kp"), METHOD("kb_method");
        final String table;
        Kind(String table) { this.table=table; }
    }
    record Doc(Kind kind,long id,String part,String version,String text) {
        byte[] hash() { return digest(text); }
    }
    static byte[] digest(String value) {
        try { return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
    private final JdbcTemplate db;
    IndexSource(JdbcTemplate db) { this.db=db; }

    // Lock the source before computing its current version; a queued old page carries IDs only.
    List<Doc> read(Kind k,long id,boolean lock) {
        String suffix=lock ? " FOR UPDATE" : "";
        if (k==Kind.QUESTION) {
            return db.query("""
                SELECT q.row_version, q.stem_html, r.id, h.context_type,
                    CASE WHEN JSON_EXTRACT(q.v2_record_json,'$.items')=JSON_EXTRACT(r.snapshot_json,'$.items')
                         THEN JSON_EXTRACT(r.snapshot_json,'$.items[*].key') END AS stable_keys
                FROM kb_question q
                LEFT JOIN kb_question_content h ON h.public_question_id=q.id
                LEFT JOIN kb_question_content_revision r ON r.id=h.current_revision_id AND r.content_id=h.id
                WHERE q.id=? AND q.status='READY' AND q.content_kind='EXERCISE'
                  AND (h.current_revision_id IS NULL OR r.id IS NOT NULL)
                """+suffix, (rs,n)->question(id,rs.getLong(1),rs.getString(2),
                        rs.getString(3),rs.getString(4),rs.getString(5)),id)
                    .stream().findFirst().orElse(List.of());
        }
        boolean kp=k==Kind.KP;
        String base=kp ? "SELECT subject,row_version,name,description FROM kb_kp WHERE id=?" :
                """
                SELECT m.subject,d.definition_version,d.name,
                       CONCAT_WS(' ',d.applies_when,d.reasoning,d.prerequisites,d.boundary_note)
                FROM kb_method m JOIN kb_method_revision d ON d.method_id=m.id
                WHERE m.id=? AND m.status='ACTIVE' AND d.review_status='VERIFIED'
                ORDER BY d.definition_version DESC LIMIT 1
                """;
        var rows=db.query(base+suffix,(r,n)->new String[]{r.getString(1),r.getString(2),r.getString(3),r.getString(4)},id);
        if (rows.isEmpty()) { return List.of(); }
        var item=rows.get(0);
        // Scope-dependent aliases cannot be silently promoted to general synonyms.
        String alias=kp ? "kb_kp_alias WHERE kp_id=?" : "kb_method_alias WHERE method_id=?";
        var words=db.queryForList("SELECT original_text FROM "+alias+
                " AND subject=? AND status='VERIFIED' AND scope_key='' ORDER BY id LIMIT 128"+suffix,
                String.class,id,item[0]);
        String text=normalize(item[2]+" "+String.join(" ",words)+" "+Objects.toString(item[3],""));
        String version="v:"+item[1]+":"+HexFormat.of().formatHex(digest(text));
        return List.of(new Doc(k,id,"",version,text));
    }

    static List<Doc> question(long id,long row,String html,String revision,String context,String stableKeys) {
        String version=revision==null ? "v:"+row : "r:"+revision;
        var body=Jsoup.parseBodyFragment(Objects.toString(html,"")).body();
        body.select("[data-part=answer],[data-part=analysis],script,style").remove();
        String whole=normalize(body.text());
        String scene=Objects.toString(context,"");
        var result=new ArrayList<Doc>();
        result.add(new Doc(Kind.QUESTION,id,"",version,whole.isEmpty()?"":normalize(whole+" "+scene)));
        if (revision==null || stableKeys==null) { return result; }
        var parts=body.select("[data-item-key]");
        List<String> keys=JSON.parseArray(stableKeys,String.class);
        if (keys==null || keys.isEmpty() || keys.size()>128 || new HashSet<>(keys).size()!=keys.size()
                || keys.stream().anyMatch(k->k==null || !k.matches("[A-Za-z0-9._-]{1,64}"))
                || !keys.equals(parts.eachAttr("data-item-key"))) { return result; }
        var common=body.clone();
        common.select("[data-item-key]").remove();
        for (var part:parts) {
            String text=normalize(part.text());
            result.add(new Doc(Kind.QUESTION,id,part.attr("data-item-key"),version,
                    text.isEmpty() ? "" : normalize(text+" "+common.text()+" "+scene)));
        }
        return result;
    }

    static String normalize(String s) {
        String value=s.replaceAll("\\s+"," ").strip();
        return value.length()<=8192 ? value : value.substring(0,value.offsetByCodePoints(0,
                Math.min(8192,value.codePointCount(0,value.length()))));
    }

    // Only current verified paths can expand a method into candidate question IDs.
    static final String METHOD_REVERSE="""
        SELECT c.public_question_id,s.part_key,c.current_revision_id FROM kb_question_solution_method sm
        JOIN kb_question_solution s ON s.id=sm.solution_revision_id
        JOIN kb_question_content_revision r ON r.id=s.revision_id
        JOIN kb_question_content c ON c.id=r.content_id AND c.current_revision_id=r.id
        JOIN kb_method_revision d ON d.method_id=sm.method_id AND d.definition_version=sm.definition_version
        JOIN kb_method m ON m.id=d.method_id
        WHERE sm.method_id=? AND m.status='ACTIVE' AND d.review_status='VERIFIED' AND s.review_status='VERIFIED'
          AND c.public_question_id IS NOT NULL AND NOT EXISTS (
          SELECT 1 FROM kb_question_solution newer WHERE newer.revision_id=s.revision_id
          AND newer.part_key=s.part_key AND newer.solution_key=s.solution_key AND newer.solution_version>s.solution_version)
        LIMIT ?
        """;
    static final String KP_REVERSE="""
        (SELECT c.public_question_id,p.part_key,c.current_revision_id FROM kb_question_part_kp p
         JOIN kb_question_content_revision r ON r.id=p.revision_id
         JOIN kb_question_content c ON c.id=r.content_id AND c.current_revision_id=r.id
         WHERE p.kp_id=? AND c.public_question_id IS NOT NULL LIMIT ?)
        UNION ALL
        (SELECT c.public_question_id,'',c.current_revision_id FROM kb_question_content_kp k
         JOIN kb_question_content c ON c.id=k.content_id WHERE k.kp_id=? AND c.public_question_id IS NOT NULL LIMIT ?)
        UNION ALL
        (SELECT k.question_id,'',NULL FROM kb_question_kp k WHERE k.kp_id=?
         AND NOT EXISTS (SELECT 1 FROM kb_question_content c WHERE c.public_question_id=k.question_id) LIMIT ?)
        LIMIT ?
        """;

    record Ref(long id,String part,String revision) {}
    List<Ref> expand(Kind kind,long id,String version,int max) {
        if (read(kind,id,false).stream().noneMatch(doc->doc.version.equals(version))) { return List.of(); }
        return db.query(kind==Kind.KP ? KP_REVERSE : METHOD_REVERSE,
                (r,n)->new Ref(r.getLong(1),r.getString(2),r.getString(3)),
                kind==Kind.KP ? new Object[]{id,max,id,max,id,max,max} : new Object[]{id,max});
    }
}
