package com.ruoyi.knowledge.layout;

import com.alibaba.fastjson2.*;
import com.ruoyi.knowledge.catalog.*;
import com.ruoyi.knowledge.domain.*;

import java.util.*;

public class KbRenderFrozenConfig {
    private KbRenderRequest request;
    private KbProduct productCatalog;
    private KbRenderV2Snapshot productV2;

    public KbRenderV2Snapshot getProductV2() { return productV2; }
    public void setProductV2(KbRenderV2Snapshot value) { productV2 = value; }

    public KbRenderRequest getRequest() {
        return request;
    }

    public void setRequest(KbRenderRequest value) {
        request = value;
    }

    public KbProduct getProductCatalog() {
        return productCatalog;
    }

    public void setProductCatalog(KbProduct value) {
        productCatalog = value;
    }
}
