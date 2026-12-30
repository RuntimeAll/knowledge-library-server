package com.ruoyi.knowledge.growth;

import com.ruoyi.common.exception.ServiceException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.time.Instant;
import java.util.Base64;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** A personal bearer token never grants permission to certify teaching evidence.
 * Each role binds the exact request including scope, owner, versions and review evidence. */
public final class GrowthPermit {
    private static final String AUTHOR = "MCowBQYDK2VwAyEA3pE7SwkSaiY6BvtcYdWrknJz+lxJXWKtXLPiHrzyv34=";
    private static final String REVIEW = "MCowBQYDK2VwAyEAFPCIOQmRkcHRjsY5Z3amWLMJ3Wy8ILu2IabTkWJB32U=";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private GrowthPermit() {}

    private static boolean signed(String key, String role, byte[] payload, String encoded)
            throws GeneralSecurityException {
        var verifier = Signature.getInstance("Ed25519");
        verifier.initVerify(KeyFactory.getInstance("Ed25519").generatePublic(
                new X509EncodedKeySpec(Base64.getDecoder().decode(key))));
        verifier.update(("growth/v1/" + role + "\n").getBytes(StandardCharsets.UTF_8));
        verifier.update(payload);
        return verifier.verify(Base64.getDecoder().decode(encoded));
    }

    public static JsonNode verify(JsonNode body, String scope) {
        return checked(body, scope, AUTHOR, REVIEW, Instant.now().getEpochSecond());
    }

    static JsonNode checked(JsonNode body, String scope, String author, String review, long now) {
        try {
            String text = body.path("payload").asString("");
            if (body.size() != 3 || text.isEmpty() || text.length() > 24576 || author.equals(review)) throw denied();
            byte[] raw = text.getBytes(StandardCharsets.UTF_8);
            if (!signed(author, "proposal", raw, body.path("proposal").asString(""))
                    || !signed(review, "review", raw, body.path("review").asString(""))) throw denied();
            JsonNode item = JSON.readTree(text);
            long expires = item.path("expires").asLong(0);
            if (!scope.equals(item.path("scope").asString("")) || expires < now || expires > now + 900
                    || !item.path("evidenceRef").asString("").matches("growth:v1:[0-9a-f]{64}")
                    || !item.path("reviewRef").asString("").matches("growth:v1:[0-9a-f]{64}")
                    || item.path("evidenceRef").equals(item.path("reviewRef"))) throw denied();
            return item;
        } catch (GeneralSecurityException | RuntimeException ex) {
            throw denied();
        }
    }

    private static ServiceException denied() {
        return new ServiceException("教学关联需有效的原提案和独立复核凭证", 403);
    }
}
