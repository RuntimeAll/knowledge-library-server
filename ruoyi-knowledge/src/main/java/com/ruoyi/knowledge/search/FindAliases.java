package com.ruoyi.knowledge.search;

import com.ruoyi.common.exception.ServiceException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.sql.DataSource;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.ruoyi.knowledge.search.FindRequest.id;
import static com.ruoyi.knowledge.search.FindRequest.optional;
import static com.ruoyi.knowledge.search.FindRequest.text;
import static com.ruoyi.knowledge.search.FindRequest.verify;

@Service
public class FindAliases {
    public record Option(String id,String name,String code,String subject) {}
    public record Choice(String key,String label) {}
    public record Receipt(String id,String status) {}
    private enum Kind {
        KP("kb_kp_alias","kp_id","SELECT id,name,CAST(id AS CHAR) AS code,subject FROM kb_kp"),
        METHOD("kb_method_alias","method_id","""
            SELECT m.id,r.name,m.method_code AS code,m.subject
            FROM kb_method m JOIN (
                SELECT method_id,name,ROW_NUMBER() OVER(PARTITION BY method_id ORDER BY definition_version DESC) AS rn
                FROM kb_method_revision WHERE review_status='VERIFIED'
            ) r ON r.method_id=m.id AND r.rn=1
            WHERE m.status='ACTIVE'
            """);
        final String table;
        final String column;
        final String query;
        Kind(String table,String column,String query) { this.table=table; this.column=column; this.query=query; }
        static Kind of(String type) {
            verify("KP".equals(type) || "METHOD".equals(type),"别名类型无效");
            return valueOf(type);
        }
    }
    private final JdbcTemplate db;
    public FindAliases(DataSource source) { db = new JdbcTemplate(source); }

    public List<Option> options(String type,String subject,String word) {
        Kind kind = Kind.of(type);
        return db.query("SELECT o.* FROM ("+kind.query+") o WHERE subject=? AND (LOCATE(?,o.name)>0 OR CONVERT(o.code USING utf8mb4) COLLATE utf8mb4_bin=?) "
                +"ORDER BY o.id LIMIT 20", (rs,i)->new Option(rs.getString("id"),rs.getString("name"),
                rs.getString("code"),rs.getString("subject")), text(subject,40),text(word,40),word);
    }

    List<Choice> choices(String subject,String phrase,String scope) {
        if (subject==null) { return List.of(); }
        String input=FindIntent.normalize(phrase);
        List<String> phrases=new java.util.ArrayList<>();
        var choices = new java.util.ArrayList<Choice>();
        for (Kind kind : Kind.values()) {
            String sql = "SELECT DISTINCT o.id,o.name,a.normalized_text,a.alias_kind FROM "+kind.table+" a JOIN ("+kind.query+") o ON o.id=a."
                    +kind.column+" AND o.subject=a.subject WHERE a.status='VERIFIED' AND a.subject=? "
                    +"AND (a.scope_key='' OR a.scope_key=?) AND LOCATE(a.normalized_text,?)>0 ORDER BY o.id LIMIT 21";
            db.query(sql,rs->{
                String word=rs.getString("normalized_text");
                if ("OLD_CODE".equals(rs.getString("alias_kind")) && !codeMatches(input,word)) { return; }
                choices.add(new Choice(kind+":"+rs.getString("id"),
                        (kind==Kind.KP?"考点 · ":"讲法 · ")+rs.getString("name")));
                phrases.add(word);
            },subject,scope,input);
        }
        if (choices.isEmpty() && input.endsWith("法")) {
            db.query("SELECT id,name FROM (" + Kind.METHOD.query + ") names WHERE subject=? AND name=? LIMIT 21",
                    rs -> {
                        choices.add(new Choice("METHOD:" + rs.getString("id"), "讲法 · " + rs.getString("name")));
                    }, subject, phrase.strip());
        }
        if (phrases.stream().distinct().count()>1 && choices.stream().distinct().count()>1) {
            throw new ServiceException("原话同时命中不同别名，请分别指定考点或讲法，不会自动舍弃条件",400);
        }
        return choices.stream().distinct().toList();
    }

    static boolean codeMatches(String text,String word) {
        return java.util.regex.Pattern.compile("(?<![a-z0-9_.-])"+java.util.regex.Pattern.quote(word)
                +"(?![a-z0-9_.-])").matcher(text).find();
    }

    String methodCode(String key,String subject) {
        return db.queryForObject("SELECT method_code FROM kb_method WHERE id=? AND subject=? AND status='ACTIVE'",
                String.class,Long.valueOf(key.substring(7)),subject);
    }

    @Transactional
    public Receipt add(Map<String,Object> obj,String actor) {
        verify(obj!=null && Set.of("type","targetId","subject","word","kind","scope","source")
                .containsAll(obj.keySet()), "别名登记字段有误");
        Kind type = Kind.of(text(obj.get("type"),8));
        String kind = text(obj.get("kind"),16),subject = text(obj.get("subject"),40);
        String scope = "".equals(obj.get("scope")) ? "" : java.util.Objects.toString(optional(obj,"scope",160),"");
        String word = text(obj.get("word"),255), term = text(FindIntent.normalize(word),255);
        String source = text(obj.get("source"),4096);
        long target = id(obj.get("targetId"));
        verify(Set.of("SPOKEN","TEXTBOOK","OLD_NAME","OLD_CODE").contains(kind)
                && (!"OLD_CODE".equals(kind) || !scope.isBlank()),"旧编码需要版次或出处范围");
        verify(!db.queryForList("SELECT id FROM ("+type.query+") o WHERE o.id=? AND subject=?",
                Long.class,target,subject).isEmpty(),"别名目标无效或跨学科");
        try {
            db.update("INSERT INTO "+type.table+"("+type.column+",subject,original_text,normalized_text,"
                    +"alias_kind,scope_key,evidence_ref,create_by) VALUES(?,?,?,?,?,?,?,?)",
                    target,subject,word,term,kind,scope,source,actor);
        } catch (DuplicateKeyException duplicate) {
            // Re-read the unique key and preserve the original review decision.
        }
        return db.queryForObject("SELECT id,status FROM "+type.table+" WHERE "+type.column
                +"=? AND subject=? AND normalized_text=? AND alias_kind=? AND scope_key=? FOR UPDATE",
                (rs,i)->new Receipt(rs.getString("id"),rs.getString("status")),target,subject,term,kind,scope);
    }

    @Transactional
    public Receipt retire(String type,String row,String actor) {
        Kind kind = Kind.of(type);
        long key = id(row);
        db.update("UPDATE "+kind.table+" SET status='RETIRED' WHERE id=? AND create_by=? AND status='PENDING'",key,actor);
        if (db.queryForList("SELECT id FROM "+kind.table+" WHERE id=? AND create_by=? AND status='RETIRED'",
                Long.class,key,actor).isEmpty()) {
            throw new ServiceException("找不到本人可撤回的待核别名",409);
        }
        return new Receipt(row,"RETIRED");
    }
}
