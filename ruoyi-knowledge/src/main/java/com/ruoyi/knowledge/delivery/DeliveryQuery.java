package com.ruoyi.knowledge.delivery;

import java.util.List;
import java.util.Map;
import java.util.Set;
import static com.ruoyi.knowledge.delivery.DeliveryEvidence.digest;
import static com.ruoyi.knowledge.delivery.DeliveryEvidence.id;
import static com.ruoyi.knowledge.delivery.DeliveryEvidence.token;
import static com.ruoyi.knowledge.delivery.DeliveryEvidence.valid;

public record DeliveryQuery(long productId, Integer versionNo, String assetId, String sha256,
                            String workId, String versionId, String memberId) {
    private static final Set<String> ALLOWED = Set.of("versionNo", "assetId", "sha256",
            "workId", "versionId", "memberId");

    public static DeliveryQuery parse(String productId, Map<String, List<String>> fields) {
        valid(ALLOWED.containsAll(fields.keySet()));
        for (var values : fields.values()) { valid(values.size() == 1 && token(values.get(0), 64)); }
        var asset = field(fields, "assetId");
        var sha = field(fields, "sha256");
        var version = field(fields, "versionNo");
        var workId = field(fields, "workId");
        var versionId = field(fields, "versionId");
        var memberId = field(fields, "memberId");
        valid((version == null) == (asset == null) && (sha == null || digest(sha)));
        valid((workId == null) == (versionId == null) && (workId == null) == (memberId == null));
        Integer number = null;
        if (asset != null) {
            id(asset);
            valid(id(version) <= Integer.MAX_VALUE);
            number = Integer.valueOf(version);
        }
        return new DeliveryQuery(id(productId), number, asset, sha, workId, versionId, memberId);
    }

    private static String field(Map<String, List<String>> fields, String name) {
        return fields.containsKey(name) ? fields.get(name).get(0) : null;
    }
}
