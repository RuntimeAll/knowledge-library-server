package com.ruoyi.knowledge.delivery;

import com.alibaba.fastjson2.JSON;
import tools.jackson.core.JsonGenerator;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.ser.std.StdSerializer;

/** Delivery permissions must also hold for the legacy product and submission response paths. */
public final class DeliverySnapshotSerializer extends StdSerializer<String> {
    public DeliverySnapshotSerializer() { super(String.class); }

    @Override
    public void serialize(String value, JsonGenerator generator, SerializationContext context) {
        if (!value.contains("deliveryEvidence")) {
            generator.writeString(value);
            return;
        }
        var safe = JSON.parseObject(value);
        safe.remove("deliveryEvidence");
        generator.writeString(safe.toJSONString());
    }
}
