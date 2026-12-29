package com.ruoyi.knowledge.personalquestion;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.ruoyi.common.core.domain.entity.SysUser;
import com.ruoyi.common.core.domain.model.LoginUser;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.mapper.PersonalLayoutMapper;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

class PersonalLayoutServiceTest {
    private final PersonalLayoutMapper db = mock(PersonalLayoutMapper.class);
    private final PersonalLayoutService service = new PersonalLayoutService(db);
    private static final String KEY = "0".repeat(64);
    private void login(long id, String name) {
        var user = new SysUser(id);
        user.setUserName(name);
        var token = new LoginUser(id, null, user, Set.of("knowledge:question:list","knowledge:question:query"));
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(token, null, List.of()));
    }
    @AfterEach void logout() { SecurityContextHolder.clearContext(); }
    @Test void ownerOnly() {
        login(13,"teacher");
        assertEquals(404,assertThrows(ServiceException.class,()->service.get(KEY)).getCode());
        verify(db).read(13,KEY);
        login(1,"admin");
        assertEquals(403,assertThrows(ServiceException.class,()->service.get(KEY)).getCode());
        login(132,"yumi-materials");
        assertEquals(403,assertThrows(ServiceException.class,()->service.get(KEY)).getCode());
        verifyNoMoreInteractions(db);
    }
    @Test void rejectInvalidDocument() {
        login(2,"teacher");
        for (String body : List.of("@", "/w==", "aGVsbG8=")) {
            var request = new PersonalLayoutService.Request(KEY,"标题",body);
            assertEquals(400,assertThrows(ServiceException.class,()->service.put(request)).getCode());
        }
        verifyNoInteractions(db);
    }
    @Test void neverTrustCorruptedBytes() {
        login(2,"teacher");
        when(db.read(2,KEY)).thenReturn(new PersonalLayoutMapper.Row(2,"个人资料",KEY,new byte[]{0}));
        assertEquals(409,assertThrows(ServiceException.class,()->service.get(KEY)).getCode());
    }
}
