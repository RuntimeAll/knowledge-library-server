package com.ruoyi.knowledge.search.index;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import com.ruoyi.knowledge.search.index.IndexSource.Kind;
import com.ruoyi.knowledge.search.index.SearchIndex.Hit;
import com.ruoyi.knowledge.search.index.SearchIndex.Recall;

final class IndexRecall {
    private final JdbcTemplate db;
    private final IndexSource source;
    private final SearchEmbedding model;
    private final LocalVectors.Postings postings;

    IndexRecall(JdbcTemplate db,SearchEmbedding model,LocalVectors.Postings postings) {
        this.db=db;this.source=new IndexSource(db);this.model=model;this.postings=postings;
    }

    record Match(Kind kind,long id,String part,String version,double score) {}
    private record Current(String version,boolean active) {}
    private static String marks(int n) { return String.join(",",Collections.nCopies(n,"?")); }

    Recall full(String text,int limit) {
        int max=Math.min(240,limit*4);
        List<Match> rows=db.query("""
            SELECT object_kind,object_id,part_key,source_version,
                   MATCH(search_text) AGAINST (? IN NATURAL LANGUAGE MODE) AS similarity
            FROM kb_search_document WHERE state NOT IN ('RETIRED','NO_TEXT')
              AND MATCH(search_text) AGAINST (? IN NATURAL LANGUAGE MODE)
            ORDER BY similarity DESC,id LIMIT ?
            """,(r,n)->new Match(Kind.valueOf(r.getString(1)),r.getLong(2),r.getString(3),
                        r.getString(4),r.getDouble(5)),text,text,max+1);
        return resolve(rows,"FULLTEXT",limit,rows.size()>max);
    }

    Recall vector(String text,int limit) {
        var raw=model.encode(text);
        if (raw.isEmpty()) { return new Recall(List.of(),List.of("VECTOR_NO_TEXT"),false); }
        var query=LocalVectors.unpack(LocalVectors.pack(raw));
        var candidates=postings.candidates(query,Math.min(384,limit*8));
        if (candidates.ids().isEmpty()) { return new Recall(List.of(),List.of(),candidates.limited()); }
        List<Object> args=new ArrayList<>(candidates.ids());
        args.add(model.version());
        var rows=db.query("""
            SELECT object_kind,object_id,part_key,source_version,embedding
            FROM kb_search_document WHERE id IN (%s) AND state='READY' AND model_version=? ORDER BY id
            """.formatted(marks(candidates.ids().size())),
                (r,n)->new Match(Kind.valueOf(r.getString(1)),r.getLong(2),r.getString(3),r.getString(4),
                        LocalVectors.cosine(query,r.getBytes(5))),args.toArray());
        rows.removeIf(m->m.score()<=0);
        rows.sort(Comparator.comparingDouble(Match::score).reversed());
        return resolve(rows,"VECTOR",limit,candidates.limited());
    }

    Recall resolve(List<Match> docs,String channel,int limit,boolean cut) {
        var potential=new ArrayList<Hit>();
        int expansions=0;
        for (Match doc:docs) {
            if (Thread.currentThread().isInterrupted()) { throw new IllegalStateException("timeout"); }
            if (doc.kind==Kind.QUESTION) {
                potential.add(new Hit(doc.id,doc.part,doc.version,channel,doc.score));
            } else if (++expansions<=6) {
                var links=source.expand(doc.kind,doc.id,doc.version,limit+1);
                cut |= links.size()>limit;
                for (var link:links) {
                    potential.add(new Hit(link.id(),link.part(),link.revision()==null? null:"r:"+link.revision(),
                            channel,doc.score));
                }
            } else { cut=true; }
        }
        if (potential.isEmpty()) { return new Recall(List.of(),List.of(),cut); }
        var ids=potential.stream().map(Hit::questionId).distinct().toArray();
        Map<Long,Current> active=new HashMap<>();
        db.query("""
            SELECT q.id,IF(c.current_revision_id IS NULL,CONCAT('v:',q.row_version),CONCAT('r:',r.id)),
                   q.status='READY' AND q.content_kind='EXERCISE'
              FROM kb_question q LEFT JOIN kb_question_content c ON c.public_question_id=q.id
              LEFT JOIN kb_question_content_revision r ON r.id=c.current_revision_id AND r.content_id=c.id
             WHERE q.id IN (%s)
            """.formatted(marks(ids.length)),r->{
                active.put(r.getLong(1),new Current(r.getString(2),r.getBoolean(3)));
            },ids);
        Set<Hit> hits=new LinkedHashSet<>();
        Set<String> seen=new HashSet<>();
        for (Hit h:potential) {
            var q=active.get(h.questionId());
            if (q==null || !q.active || q.version==null) { continue; }
            if (h.sourceVersion()!=null && !q.version.equals(h.sourceVersion())) { continue; }
            if (q.version.startsWith("v:") && !h.partKey().isEmpty()) { continue; }
            if (!seen.add(h.questionId()+"/"+h.partKey())) { continue; }
            if (hits.size()==limit) { cut=true; break; }
            hits.add(new Hit(h.questionId(),h.partKey(),q.version,channel,h.score()));
        }
        return new Recall(List.copyOf(hits),List.of(),cut);
    }
}
