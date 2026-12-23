package com.ruoyi.knowledge.search.index;

import java.util.Map;

/** Local CPU provider. Change version whenever tokenization or weights change. */
public interface SearchEmbedding {
    String version();
    Map<Integer,Float> encode(String text);
}
