package com.ruoyi.knowledge.search;

import com.alibaba.fastjson2.JSON;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.search.index.SearchIndex;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.sql.DataSource;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static com.ruoyi.knowledge.search.FindRequest.id;
import static com.ruoyi.knowledge.search.FindRequest.key;
import static com.ruoyi.knowledge.search.FindRequest.optional;
import static com.ruoyi.knowledge.search.FindRequest.text;
import static com.ruoyi.knowledge.search.FindRequest.verify;
import static com.ruoyi.knowledge.search.FindRequest.version;

/** Changes are opt-in. A search, solve, or review of an unrelated question never writes through here. */
@Service
public class TeachingEvidence {
    private static final String PENDING="PENDING";
    private static final String VERIFIED="VERIFIED";
    private static final String STATUS="review_status";
    private static final String EVIDENCE="evidence_ref";
    private static final String REVISION="SELECT * FROM kb_method_revision WHERE method_id=? ORDER BY definition_version DESC LIMIT 1 FOR UPDATE";
    private static final String BOOK="SELECT id,method_code,subject,parent_code,status FROM kb_method WHERE ";
    private static final Set<String> PROPOSE=Set.of("subject","methodCode","name","appliesWhen","reasoning",
            "boundaryNote","prerequisites","parentCode","expectedDefinitionVersion","evidenceRef");
    private final JdbcTemplate db;
    private final FindQuestionBody questions;
    private final ApplicationEventPublisher events;

    public TeachingEvidence(DataSource source,FindQuestionBody questions,ApplicationEventPublisher events) {
        db=new JdbcTemplate(source);
        this.questions=questions;
        this.events=events;
    }

    public record Binding(String outlineId, String nodeId, String outlineTitle, String nodeTitle, String subject,
                          String textbookVersion, String grade, String term, String edition) { }

    public record Definition(String methodId,String methodCode,String subject,String parentCode,String status,
            int definitionVersion,String reviewStatus,String name,String appliesWhen,String reasoning,
            String prerequisites,String boundaryNote,List<Binding> outlineBindings) {
        Definition withBindings(List<Binding> positions) {
            return new Definition(methodId,methodCode,subject,parentCode,status,definitionVersion,reviewStatus,name,
                    appliesWhen,reasoning,prerequisites,boundaryNote,positions);
        }
    }
    public record Receipt(String id,int version,String status,boolean reused) {}

    public List<Definition> methods(String subject,String keyword) {
        return methods(subject, keyword, false);
    }

    public List<Definition> methods(String subject, String keyword, boolean review) {
        return methods(subject, keyword, review, Map.of());
    }

    @Transactional(readOnly = true)
    public List<Definition> methods(String subject, String keyword, boolean review, Map<String,String> options) {
        return new MethodDirectory(db).lookup(subject, keyword, review, MethodScope.parse(options));
    }

    public MethodDirectory.Page examples(String subject, String code, String after, int limit, String author) {
        return new MethodDirectory(db).examples(subject, code, after, limit, author);
    }

    private static void check(boolean ok) {
        if (!ok) { throw new ServiceException("证据、对象或版本已变化，请查回原记录",409); }
    }
    private static void fields(Map<String,Object> input,Set<String> allowed) {
        verify(input!=null && allowed.containsAll(input.keySet()),"请核对本次维护字段");
    }
    private static void other(String actor,Map<String,Object> row) {
        if (actor.equalsIgnoreCase((String)row.get("create_by"))) {
            throw new ServiceException("请由另一位复核人处理",403);
        }
    }
    private static String decision(Map<String,Object> input) {
        String result=text(input.get("decision"),12);
        verify(Set.of(VERIFIED,"REJECTED").contains(result),"复核结论无效");
        return result;
    }
    private static String reviewed(String source,String actor,Map<String,Object> input) {
        String ref=text(input.get("reviewRef"),4096);
        return JSON.toJSONString(Map.of("source",source,"reviewer",actor,"reviewRef",ref));
    }
    private static void replay(Map<String,Object> current,String actor,Map<String,Object> input) {
        var obj=JSON.parseObject(current.get(EVIDENCE).toString());
        check(actor.equals(obj.getString("reviewer")) && text(input.get("reviewRef"),4096).equals(obj.getString("reviewRef")));
    }

    private Map<String,Object> one(String sql,Object... args) {
        var rows=db.queryForList(sql,args);
        check(rows.size()==1);
        return rows.get(0);
    }

    @Transactional
    public Receipt propose(Map<String,Object> input,String actor) {
        fields(input,PROPOSE);
        String subject=text(input.get("subject"),40),code=key(input.get("methodCode"));
        String name=text(input.get("name"),160),reason=text(input.get("reasoning"),4096);
        String applies=text(input.get("appliesWhen"),4096),source=text(input.get("evidenceRef"),4096);
        String pre=optional(input,"prerequisites",2048),boundary=text(input.get("boundaryNote"),2048);
        long prev=version(input.get("expectedDefinitionVersion"));
        verify(prev<Integer.MAX_VALUE,"定义版越界");
        String parent=input.containsKey("parentCode")?key(input.get("parentCode")):null;
        if (parent!=null) {
            verify(!parent.equals(code),"上位方法不能是本方法");
            one(BOOK+"method_code=? AND subject=? AND status='ACTIVE' FOR UPDATE",parent,subject);
        }
        if (prev==0) {
            try {
                db.update("INSERT INTO kb_method(method_code,subject,parent_code,create_by) VALUES(?,?,?,?)",code,subject,parent,actor);
            } catch (DuplicateKeyException duplicate) {
                // Resolve retries against the immutable definition, not just the method code.
            }
        }
        var method=one(BOOK+"method_code=? AND subject=? AND status<>'RETIRED' FOR UPDATE",code,subject);
        check(Objects.equals(parent,method.get("parent_code")));
        long mid=id(method.get("id"));
        var rows=db.queryForList(REVISION,mid);
        int next=(int)prev+1;
        if (!rows.isEmpty()) {
            var cur=rows.get(0);
            long latest=id(cur.get("definition_version"));
            if (latest==next) {
                check(actor.equals(cur.get("create_by")) && name.equals(cur.get("name")) && reason.equals(cur.get("reasoning"))
                        && applies.equals(cur.get("applies_when")) && boundary.equals(cur.get("boundary_note"))
                        && Objects.equals(pre,cur.get("prerequisites")));
                String stored=cur.get(EVIDENCE).toString();
                check(source.equals(PENDING.equals(cur.get(STATUS))?stored:JSON.parseObject(stored).getString("source")));
                return new Receipt(Long.toString(mid),next,cur.get(STATUS).toString(),true);
            }
            check(latest==prev && !PENDING.equals(cur.get(STATUS)));
        } else { check(prev==0); }
        db.update("""
           INSERT INTO kb_method_revision(method_id,definition_version,name,applies_when,reasoning,prerequisites,
                   boundary_note,evidence_ref,create_by) VALUES(?,?,?,?,?,?,?,?,?)
           """,mid,next,name,applies,reason,pre,boundary,source,actor);
        return new Receipt(Long.toString(mid),next,PENDING,false);
    }

    @Transactional
    public Receipt review(String key,Map<String,Object> input,String actor) {
        fields(input,Set.of("decision","reviewRef","definitionVersion"));
        String result=decision(input);
        long mid=id(key),current=id(input.get("definitionVersion"));
        one(BOOK+"id=? AND status<>'RETIRED' FOR UPDATE",mid);
        var row=one(REVISION,mid);
        other(actor,row);
        check(current==id(row.get("definition_version")));
        if (result.equals(row.get(STATUS))) {
            replay(row,actor,input);
            return new Receipt(key,(int)current,result,true);
        }
        check(PENDING.equals(row.get(STATUS)));
        String evidence=reviewed(row.get(EVIDENCE).toString(),actor,input);
        check(db.update("UPDATE kb_method_revision SET review_status=?,evidence_ref=? WHERE method_id=? AND definition_version=? AND review_status='PENDING'",
                result,evidence,mid,current)==1);
        if (VERIFIED.equals(result)) {
            check(db.update("UPDATE kb_method SET status='ACTIVE',row_version=row_version+1 WHERE id=?",mid)==1);
            events.publishEvent(new SearchIndex.Changed("METHOD",mid));
        }
        return new Receipt(key,(int)current,result,false);
    }

    @Transactional
    public Receipt alias(String type,String rowKey,Map<String,Object> input,String actor) {
        fields(input,Set.of("targetId","subject","word","decision","reviewRef"));
        verify("KP".equals(type)||"METHOD".equals(type),"别名类型无效");
        boolean kp="KP".equals(type);
        String table=kp?"kb_kp_alias":"kb_method_alias";
        String field=kp?"kp_id":"method_id";
        String subject=text(input.get("subject"),40),word=text(input.get("word"),255);
        String result=decision(input);
        long target=id(input.get("targetId")),link=id(rowKey);
        one(kp?"SELECT id FROM kb_kp WHERE id=? AND subject=? FOR UPDATE"
                :BOOK+"id=? AND subject=? AND status='ACTIVE' FOR UPDATE",target,subject);
        var row=one("SELECT * FROM "+table+" WHERE id=? FOR UPDATE",link);
        other(actor,row);
        check(word.equals(row.get("original_text")) && target==id(row.get(field)) && subject.equals(row.get("subject")));
        if (result.equals(row.get("status"))) {
            replay(row,actor,input);
            return new Receipt(rowKey,1,result,true);
        }
        check(PENDING.equals(row.get("status")));
        String evidence=reviewed(row.get(EVIDENCE).toString(),actor,input);
        check(db.update("UPDATE "+table+" SET status=?,evidence_ref=? WHERE id=? AND status='PENDING'",
                result,evidence,link)==1);
        if (VERIFIED.equals(result)) { events.publishEvent(new SearchIndex.Changed(type,target)); }
        return new Receipt(rowKey,1,result,false);
    }

    @SuppressWarnings("unchecked")
    @Transactional
    public Map<String,Object> link(Map<String,Object> input,String actor) {
        fields(input,Set.of("pin","kpId","role","evidenceRef"));
        verify(input.get("pin") instanceof Map<?,?>,"请指定实际题版和问键");
        var pin=(Map<String,Object>)input.get("pin");
        fields(pin,Set.of("questionId","rowVersion","contentRevisionId","contentHash","partKey","requiresPartKeys"));
        long question=id(pin.get("questionId")),revision=id(pin.get("contentRevisionId")),point=id(input.get("kpId"));
        String part=key(pin.get("partKey")),role=text(input.get("role"),9),source=text(input.get("evidenceRef"),4096);
        verify(Set.of("PRIMARY","SECONDARY").contains(role),"请核对主辅考点");
        one("SELECT id FROM kb_question WHERE id=? AND row_version=? FOR UPDATE",question,version(pin.get("rowVersion")));
        var current=questions.pinned(pin,true);
        check(pin.get("requiresPartKeys") instanceof List<?> required && questions.parts(current).stream()
                .anyMatch(piece->part.equals(piece.part()) && piece.requires().equals(required)));
        one("SELECT id FROM kb_kp WHERE id=? AND subject=? FOR UPDATE",point,current.getSubject());
        var existing=db.queryForList("SELECT role,evidence_ref FROM kb_question_part_kp WHERE revision_id=? AND part_key=? AND kp_id=? FOR UPDATE",
                revision,part,point);
        boolean reused=!existing.isEmpty();
        if (reused) {
            check(role.equals(existing.get(0).get("role")) && source.equals(existing.get(0).get(EVIDENCE)));
        } else {
            try {
                db.update("INSERT INTO kb_question_part_kp(revision_id,part_key,kp_id,role,evidence_ref,create_by) VALUES(?,?,?,?,?,?)",
                        revision,part,point,role,source,actor);
            } catch (DuplicateKeyException duplicate) {
                throw new ServiceException("本问已有不同主考点，请核实原记录",409);
            }
            events.publishEvent(new SearchIndex.Changed("QUESTION",question));
        }
        var read=one("SELECT role,evidence_ref FROM kb_question_part_kp WHERE revision_id=? AND part_key=? AND kp_id=?",
                revision,part,point);
        check(role.equals(read.get("role")) && source.equals(read.get(EVIDENCE)));
        return Map.of("questionId",Long.toString(question),"revisionId",Long.toString(revision),"partKey",part,
                "kpId",Long.toString(point),"role",role,"reused",reused);
    }
}
