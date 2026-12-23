package com.ruoyi.knowledge.service;

import com.ruoyi.knowledge.delivery.DeliveryEvidence;
import com.ruoyi.knowledge.domain.KbProduct;
import com.ruoyi.knowledge.layout.KbSourceTemplateArchive;

import java.util.List;

public interface IKbProductService {
    List<KbProduct> list(com.ruoyi.knowledge.catalog.KbCatalogQuery query);

    void prepareQuery(com.ruoyi.knowledge.catalog.KbCatalogQuery query);
    KbProduct catalog(Long id,com.ruoyi.knowledge.catalog.KbCatalogCommand command,String actor);
    KbProduct get(Long id);

    KbProduct create(KbProduct data);
    KbProduct createDelivery(KbProduct data, DeliveryEvidence evidence);
    KbProduct create(KbProduct data, KbSourceTemplateArchive sourceTemplateArchive);

    /** Used only inside a guarded transaction that registers the complete work version. */
    KbProduct createForComposition(KbProduct data);

    KbProduct update(KbProduct data);

    void delete(Long[] ids);

    Removal removeFromLibrary(Long id, Long rowVersion, String actor);

    enum RemovalMode { DELETED, RETIRED }

    record Removal(RemovalMode mode) {}

    List<KbProduct> versions(Long id);
}
