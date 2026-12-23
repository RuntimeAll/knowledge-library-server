package com.ruoyi.knowledge.search.index;

import java.nio.ByteBuffer;
import java.text.Normalizer;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

/** A lexical sparse vector. Uses neither a remote model nor an inference of a method from a keyword. */
final class LocalVectors implements SearchEmbedding {
    private static final int TERMS = 96;
    public String version() { return "zh-cpu-grams-1"; }

    public Map<Integer,Float> encode(String text) {
        Map<Integer,Float> freq = new HashMap<>();
        String norm = Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        int[] cp = norm.codePoints().limit(8192).toArray();
        for (int i = 0; i < cp.length; i++) {
            int hash = 0x811c9dc5;
            for (int k=0; k<3 && i+k<cp.length; k++) {
                int c = cp[i+k];
                if (!Character.isLetterOrDigit(c) && "+-=<>÷×".indexOf(c)<0) { break; }
                hash = (hash ^ c) * 0x01000193;
                freq.merge(hash, k==0 ? .32f : k==1 ? 1f : 1.15f, (a,b)->Math.min(a+b,2f*b));
            }
        }
        return freq.entrySet().stream().sorted(Map.Entry.<Integer,Float>comparingByValue().reversed()
                .thenComparing(Map.Entry.comparingByKey())).limit(TERMS)
                .collect(Collectors.toMap(Map.Entry::getKey,Map.Entry::getValue));
    }

    static byte[] pack(Map<Integer,Float> terms) {
        if (terms.isEmpty() || terms.size()>TERMS) { throw new IllegalArgumentException("vector size"); }
        double norm=0;
        for (float w:terms.values()) {
            if (!Float.isFinite(w) || w<=0) { throw new IllegalArgumentException("invalid weight"); }
            norm+=(double)w*w;
        }
        ByteBuffer buf=ByteBuffer.allocate(terms.size()*8);
        double scale=Math.sqrt(norm);
        new TreeMap<>(terms).forEach((id,w)->buf.putInt(id).putFloat((float)(w/scale)));
        return buf.array();
    }

    static Map<Integer,Float> unpack(byte[] data) {
        if (data==null || data.length==0 || data.length%8!=0 || data.length>8*TERMS) {
            throw new IllegalArgumentException("vector format");
        }
        ByteBuffer b=ByteBuffer.wrap(data);
        Map<Integer,Float> v=new HashMap<>();
        double norm=0;
        while (b.hasRemaining()) {
            int id=b.getInt();
            float w=b.getFloat();
            if (!Float.isFinite(w) || w<=0 || v.put(id,w)!=null) { throw new IllegalArgumentException("vector term"); }
            norm+=(double)w*w;
        }
        if (Math.abs(norm-1)>.001) { throw new IllegalArgumentException("vector norm"); }
        return v;
    }

    static double cosine(Map<Integer,Float> query, byte[] data) {
        double sum=0;
        for (var term:unpack(data).entrySet()) { sum+=term.getValue()*query.getOrDefault(term.getKey(),0f); }
        return Math.min(1,sum);
    }

    /** Fixed upper bound on memory. Collisions only nominate candidates, never supply the final score. */
    static final class Postings {
        private static final int BINS=32768, WIDTH=48;
        private final long[][] rows=new long[BINS][];
        private final int[] count=new int[BINS];
        private static int bin(int t) { return (t^(t>>>16)) & (BINS-1); }

        synchronized void index(long id, byte[] vector) {
            for (int term:unpack(vector).keySet()) {
                int slot=bin(term);
                long[] ids=rows[slot];
                if (ids==null) { ids=rows[slot]=new long[WIDTH]; }
                boolean found=false;
                for (long x:ids) { if (x==id) { found=true;break; } }
                if (!found) { ids[Math.floorMod(count[slot]++,WIDTH)]=id; }
            }
        }

        record Candidates(List<Long> ids, boolean limited) {}
        synchronized Candidates candidates(Map<Integer,Float> terms,int max) {
            Map<Long,Double> votes=new HashMap<>();
            boolean truncated=false;
            for (var term:terms.entrySet()) {
                int b=bin(term.getKey());
                if (rows[b]==null) { continue; }
                truncated |= count[b]>WIDTH;
                for (long id:rows[b]) {
                    if (id!=0) {
                        votes.merge(id,term.getValue()/Math.sqrt(Math.max(1,count[b])),Double::sum);
                    }
                }
            }
            var best=votes.entrySet().stream().sorted(Map.Entry.<Long,Double>comparingByValue().reversed()
                    .thenComparing(Map.Entry.comparingByKey())).limit(max).map(Map.Entry::getKey).toList();
            return new Candidates(best,truncated || votes.size()>max);
        }
    }
}
