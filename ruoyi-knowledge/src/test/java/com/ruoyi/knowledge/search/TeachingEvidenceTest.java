package com.ruoyi.knowledge.search;

import com.ruoyi.common.exception.ServiceException;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import javax.sql.DataSource;
import java.util.Map;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class TeachingEvidenceTest {
    private final DataSource ds=mock(DataSource.class);
    private final FindQuestionBody body=mock(FindQuestionBody.class);
    private final ApplicationEventPublisher changes=mock(ApplicationEventPublisher.class);
    private final TeachingEvidence service=new TeachingEvidence(ds,body,changes);
    private void reject(Runnable work) {
        var problem=assertThrows(ServiceException.class,work::run);
        assertEquals(400,problem.getCode());
        verifyNoInteractions(body,changes);
    }
    @Test void rejectUndeclaredApproval() {
        reject(()->service.propose(Map.of("subject","MATH","status","ACTIVE"),"author"));
        reject(()->service.review("1",Map.of("decision","AUTO"),"review"));
    }
    @Test void rejectRoleInjection() {
        reject(()->service.alias("POINT","2",Map.of(),"owner"));
        reject(()->service.alias("METHOD","2",Map.of("createBy","reviewer"),"owner"));
    }
    @Test void noAnonymousPointOrWhole() {
        reject(()->service.link(Map.of("pin",Map.of("questionId","7","contentRevisionId","4","partKey",""),
                "kpId","15","role","PRIMARY","evidenceRef","check"),"reader"));
        reject(()->service.link(Map.of("pin",true),"reader"));
    }
    @Test void requireEvidenceAndBoundary() {
        reject(()->service.propose(Map.of("subject","MATH","methodCode","D1","name","比较",
                "reasoning","求两数之差","appliesWhen","已知大小","expectedDefinitionVersion",0,"evidenceRef","ex"),"writer"));
        reject(()->service.methods("MATH"," "));
    }
}
