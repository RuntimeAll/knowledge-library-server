package com.ruoyi.knowledge.personalstudent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ruoyi.common.core.domain.entity.SysUser;
import com.ruoyi.common.core.domain.model.LoginUser;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.mapper.PersonalStudentMapper;
import com.ruoyi.knowledge.personalstudent.PersonalStudentModels.Archive;
import com.ruoyi.knowledge.personalstudent.PersonalStudentModels.Edit;
import com.ruoyi.knowledge.personalstudent.PersonalStudentModels.Row;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import tools.jackson.databind.json.JsonMapper;

class PersonalStudentServiceTest {
    @AfterEach
    void logout() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void schoolYearMovesOnJulyFirstAndNoGradeCanBeStoredIndependentlyOfPhone() {
        LocalDate june30 = LocalDate.of(2026, 6, 30);
        LocalDate july1 = LocalDate.of(2026, 7, 1);
        Row anchor = row(1, false);
        assertEquals(2025, PersonalStudentService.schoolYear(june30));
        assertEquals(2026, PersonalStudentService.schoolYear(july1));
        assertEquals(7, PersonalStudentService.view(anchor, june30).currentGradeNo());
        assertEquals(8, PersonalStudentService.view(anchor, july1).currentGradeNo());
        assertEquals("八年级", PersonalStudentService.view(anchor, july1).gradeLabel());

        var defaultYear = PersonalStudentService.values(new Edit(" 学生甲 ", 3, null,
                "1", "浙教版", null, "#0F766E", null), june30);
        assertEquals("学生甲", defaultYear.name);
        assertEquals(2025, defaultYear.gradeYear);
        assertEquals("MATH", defaultYear.subject);
        assertEquals("ZHEJIAO", defaultYear.textbookVersion);
        assertEquals("#0f766e", defaultYear.color);
        assertNull(defaultYear.parentPhone);
        assertNull(PersonalStudentService.values(new Edit("学生甲", null, null, null, null, null, null, null), june30).gradeYear);
        assertError(400, () -> PersonalStudentService.values(new Edit("学生甲", null, 2025, null, null, null, null, null), june30));
        assertError(400, () -> PersonalStudentService.values(new Edit(" ", null, null, null, null, null, null, null), june30));
    }

    @Test
    void archivesRequireExactJsonBooleanAndOwnerVersionOnMutation() {
        var json = JsonMapper.builder().build();
        assertEquals(Boolean.TRUE, json.readValue("{\"archived\":true,\"rowVersion\":\"2\"}", Archive.class).archived());
        assertNull(json.readValue("{\"archived\":\"true\",\"rowVersion\":\"2\"}", Archive.class).archived());
        assertNull(json.readValue("{\"archived\":1,\"rowVersion\":\"2\"}", Archive.class).archived());

        PersonalStudentMapper mapper = mock(PersonalStudentMapper.class);
        PersonalStudentService service = new PersonalStudentService(mapper);
        login(1);
        assertError(404, () -> service.get(42));
        assertError(404, () -> service.archive(42, new Archive(true, "1")));
        verify(mapper).find(1, 42);
        verify(mapper).lock(1, 42);

        login(7);
        when(mapper.lock(7, 42)).thenReturn(row(2, false));
        assertError(400, () -> service.archive(42, new Archive(null, "2")));
        assertError(409, () -> service.archive(42, new Archive(true, "1")));
        verify(mapper, never()).archive(7, 42, 1, true);
        assertEquals(false, service.archive(42, new Archive(false, "2")).archived());
        verify(mapper, never()).archive(7, 42, 2, false);
        when(mapper.archive(7, 42, 2, true)).thenReturn(1);
        when(mapper.find(7, 42)).thenReturn(row(3, true));
        assertEquals("3", service.archive(42, new Archive(true, "2")).rowVersion());
    }

    private static Row row(long version, boolean archived) {
        return new Row(42, version, "学生甲", 7, 2025, "MATH", "ZHEJIAO", "138****0001", "13800000001",
                null, archived, LocalDateTime.now(), LocalDateTime.now());
    }

    private static void login(long owner) {
        SysUser user = new SysUser(owner);
        user.setUserName("student-test");
        var principal = new LoginUser(owner, null, user, Set.of("*:*:*"));
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(principal, null, List.of()));
    }

    private static void assertError(int code, Runnable action) {
        assertEquals(code, assertThrows(ServiceException.class, action::run).getCode());
    }
}
