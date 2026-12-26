package com.ruoyi.web.controller.knowledge;

import org.junit.jupiter.api.Test;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.search.TeachingEvidence;
import org.springframework.util.LinkedMultiValueMap;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import org.springframework.security.access.prepost.PreAuthorize;
import java.util.Arrays;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;

class KbTeachingControllerTest {
    private String gate(String name) {
        var method=Arrays.stream(KbTeachingController.class.getDeclaredMethods())
                .filter(m->m.getName().equals(name)).findFirst().orElseThrow();
        return method.getAnnotation(PreAuthorize.class).value();
    }
    @Test void allowGradeWithoutKeywordButNotRepeatedKeys() {
        var service=mock(TeachingEvidence.class);
        var controller=new KbTeachingController(service);
        var request=new LinkedMultiValueMap<String,String>();
        request.add("subject","MATH");
        request.add("grade","G4");
        controller.methods(request);
        verify(service).methods("MATH",null,false,Map.of("grade","G4"));
        request.add("grade","G5");
        assertThrows(ServiceException.class,()->controller.methods(request));
    }

    @Test void lookupNeverGrantsWrite() {
        assertTrue(gate("examples").contains("question:query"));
        assertTrue(gate("examples").contains("question:list"));
        assertTrue(gate("methods").contains("question:query"));
        assertFalse(gate("methods").contains("question:edit"));
        assertTrue(gate("propose").contains("question:edit"));
        assertTrue(gate("review").contains("question:approve"));
    }
    @Test void linkAndAliasCheckTheirOwnDomain() {
        for (String operation:new String[]{"link","alias"}) {
            for (String role:new String[]{"question:query","question:approve","kp:query","kp:edit"}) {
                assertTrue(gate(operation).contains(role));
            }
        }
        assertTrue(gate("alias").contains("#type=='METHOD'"));
        assertTrue(gate("alias").contains("#type=='KP'"));
    }
}
