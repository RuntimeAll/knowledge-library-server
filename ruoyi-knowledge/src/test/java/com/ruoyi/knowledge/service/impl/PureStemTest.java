package com.ruoyi.knowledge.service.impl;

import com.ruoyi.common.core.domain.model.LoginUser;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.dto.KbQuestionQuery;
import com.ruoyi.knowledge.mapper.KbQuestionMapper;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class PureStemTest {
    private final KbQuestionMapper mapper = mock(KbQuestionMapper.class);
    private final KbQuestionServiceImpl service =
            new KbQuestionServiceImpl(mapper, null, null, null, null, null, null, null);

    private KbQuestionQuery query(String text) {
        var query = new KbQuestionQuery();
        query.setPurpose("MAINTENANCE");
        query.setMatchMode("PURE_STEM");
        query.setQuery(text);
        return query;
    }

    @Test
    void pastedAndPrecleanedQueriesHaveTheSameKey() {
        String key = "2024成都马拉松于10月27日730开赛";
        for (String text : List.of("第6题 计算题 ２０２４ 成都马拉松于 10 月 27 日 7：30 开赛。",
                "6、计算题2024成都马拉松于10月27日7:30开赛", key)) {
            var request = query(text);
            service.prepareQuery(request);
            assertEquals(key, request.getQuery());
        }
    }

    @Test
    void punctuationAndOperatorsOnlyAffectCandidateSearch() {
        var request = query("1.3 km，ＡＢ×3＋x²—π！_%");
        service.prepareQuery(request);
        assertEquals("13kmAB3x²π", request.getQuery());
        for (String mode : List.of("CONTAINS", "FULLTEXT")) {
            var other = query("7:30 跑 x² + 2.5");
            other.setMatchMode(mode);
            service.prepareQuery(other);
            assertEquals("7:30 跑 x² + 2.5", other.getQuery());
        }
    }

    @Test
    void emptyOversizedAndOrdinaryQueriesCannotOpenMaintenanceScope() {
        for (String text : new String[] {null, "", "第6题 计算题！％　", "。+ - _", "汉".repeat(201)}) {
            var request = query(text);
            assertEquals(400, assertThrows(ServiceException.class, () -> service.prepareQuery(request)).getCode());
        }
        for (String purpose : new String[] {null, "NORMAL"}) {
            var request = query("测距轮");
            request.setPurpose(purpose);
            assertEquals(400, assertThrows(ServiceException.class, () -> service.prepareQuery(request)).getCode());
        }
        verifyNoInteractions(mapper);
    }

    @Test
    void maintenanceStillRequiresQuestionReadPermission() {
        var request = query("成都马拉松");
        service.prepareQuery(request);
        var user = new LoginUser();
        user.setPermissions(Set.of("knowledge:question:list"));
        var prior = SecurityContextHolder.getContext();
        try {
            var context = SecurityContextHolder.createEmptyContext();
            context.setAuthentication(new UsernamePasswordAuthenticationToken(user, null, List.of()));
            SecurityContextHolder.setContext(context);
            assertEquals(403, assertThrows(ServiceException.class, () -> service.list(request)).getCode());
            verifyNoInteractions(mapper);
            user.setPermissions(Set.of("knowledge:question:list", "knowledge:question:query"));
            when(mapper.selectList(request)).thenReturn(List.of());
            assertEquals(List.of(), service.list(request));
        } finally {
            SecurityContextHolder.setContext(prior);
        }
    }
}
