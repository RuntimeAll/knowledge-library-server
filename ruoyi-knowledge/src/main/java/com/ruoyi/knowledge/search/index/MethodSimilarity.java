package com.ruoyi.knowledge.search.index;

import org.springframework.jdbc.core.JdbcTemplate;
import java.util.Comparator;
import java.util.List;

/** Bounded, read-only fallback for a missed label. Never supplies an automatic method binding. */
public final class MethodSimilarity {
    private MethodSimilarity() { }
    private record Hit(long id, double score) { }

    public static List<Long> candidates(JdbcTemplate db, String subject, String word) {
        var local = new LocalVectors();
        var encoded = local.encode(word);
        if (encoded.isEmpty()) {
            return List.of();
        }
        var query = LocalVectors.unpack(LocalVectors.pack(encoded));
        var results = db.query("""
                SELECT d.object_id,d.embedding FROM kb_search_document d
                JOIN kb_method m ON m.id=d.object_id AND m.subject=? AND m.status='ACTIVE'
                WHERE d.object_kind='METHOD' AND d.state='READY' AND d.model_version=?
                  AND MATCH(d.search_text) AGAINST (? IN NATURAL LANGUAGE MODE)
                ORDER BY MATCH(d.search_text) AGAINST (? IN NATURAL LANGUAGE MODE) DESC, d.id LIMIT 48
                """, (r, i) -> new Hit(r.getLong(1), score(query, r.getBytes(2))),
                subject, local.version(), word, word);
        return results.stream().filter(h -> h.score() > 0.15)
                .sorted(Comparator.comparingDouble(Hit::score).reversed()).limit(8).map(Hit::id).toList();
    }

    private static double score(java.util.Map<Integer,Float> query, byte[] vector) {
        try {
            return LocalVectors.cosine(query, vector);
        } catch (IllegalArgumentException badVector) {
            return 0;
        }
    }
}
