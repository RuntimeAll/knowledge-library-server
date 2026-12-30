package com.ruoyi.knowledge.growth;

import static org.junit.jupiter.api.Assertions.*;
import com.ruoyi.common.exception.ServiceException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class GrowthPermitTest {
    private final JsonMapper json=JsonMapper.builder().build();
    private String key(KeyPair pair) { return Base64.getEncoder().encodeToString(pair.getPublic().getEncoded()); }
    private String sign(String role, String content, KeyPair pair) throws Exception {
        Signature sig=Signature.getInstance("Ed25519");
        sig.initSign(pair.getPrivate());
        sig.update(("growth/v1/"+role+"\n"+content).getBytes(StandardCharsets.UTF_8));
        return Base64.getEncoder().encodeToString(sig.sign());
    }

    @Test void scopedShortLivedIndependentReview() throws Exception {
        var gen=KeyPairGenerator.getInstance("Ed25519");
        var a=gen.generateKeyPair();
        var b=gen.generateKeyPair();
        String data=json.createObjectNode().put("scope","link").put("expires",600).put("ownerId","8")
                .put("evidenceRef","growth:v1:"+"4".repeat(64)).put("reviewRef","growth:v1:"+"5".repeat(64)).toString();
        var body=json.createObjectNode().put("payload",data)
                .put("proposal",sign("proposal",data,a)).put("review",sign("review",data,b));
        assertEquals("8",GrowthPermit.checked(body,"link",key(a),key(b),1).path("ownerId").asString());
        assertThrows(ServiceException.class,()->GrowthPermit.checked(body,"link",key(a),key(a),1));
        assertThrows(ServiceException.class,()->GrowthPermit.checked(body,"definition",key(a),key(b),1));
        assertThrows(ServiceException.class,()->GrowthPermit.checked(body,"link",key(a),key(b),601));
        assertThrows(ServiceException.class,()->GrowthPermit.verify(body,"link"));
        body.put("payload", data.replace("\"8\"","\"9\""));
        assertThrows(ServiceException.class,()->GrowthPermit.checked(body,"link",key(a),key(b),1));
    }

    @Test void proposalAloneCannotConferApproval() {
        ObjectNode item=json.createObjectNode().put("decision","APPROVE").put("independent",true)
                .put("diagnosable",true).put("distinct",true).put("checkedHistory",true);
        item.putObject("request");
        var basis=item.putObject("basis");
        for(String key:new String[]{"boundary","positive","nearest","distinction","placement","reasoning","review"}) {
            basis.put(key,"必须给出具体依据"+key);
        }
        assertDoesNotThrow(()->GrowthReview.validate(item));
        item.put("checkedHistory",false);
        assertThrows(ServiceException.class,()->GrowthReview.validate(item));
        item.put("checkedHistory",true);
        basis.put("positive",basis.path("boundary").asString());
        assertThrows(ServiceException.class,()->GrowthReview.validate(item));
    }
}
