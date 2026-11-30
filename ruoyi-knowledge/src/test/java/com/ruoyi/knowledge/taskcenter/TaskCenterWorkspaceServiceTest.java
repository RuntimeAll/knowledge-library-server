package com.ruoyi.knowledge.taskcenter;

import com.ruoyi.common.core.domain.entity.SysUser;
import com.ruoyi.common.core.domain.model.LoginUser;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.taskcenter.mapper.TaskCenterMapper;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TaskCenterWorkspaceServiceTest {
    private final TaskCenterMapper mapper = mock(TaskCenterMapper.class);
    private final TaskCenterAccess access = new TaskCenterAccess("worker", "admin-test", "mac");
    private final TaskCenterWorkspaceService workspace = new TaskCenterWorkspaceService(mapper, access);

    @AfterEach
    void clearAuthentication() { SecurityContextHolder.clearContext(); }

    @Test
    void directChildReadKeepsRequestedMemberOwnerAndPageBounded() {
        login(130, "admin-test");
        when(mapper.work("child")).thenReturn(work("130", "task-center/v1"));
        var query = new TaskCenterRows.WorkspaceQuery("130", "child", null, null, 1, 1);
        var historical = new TaskCenterRows.Round();
        historical.id = "original-submission";
        historical.workOrderId = "root";
        historical.revision = 1;
        historical.configJson = "{}";
        when(mapper.countWorkspaceRounds(query)).thenReturn(2L);
        when(mapper.workspaceRounds(query)).thenReturn(List.of(historical));

        var page = workspace.rounds("child", 2, 1);
        assertEquals(2, page.total());
        assertEquals(2, page.pageNum());
        assertEquals(1, page.pageSize());
        assertEquals("root", page.rows().get(0).taskId());
        assertEquals("original-submission", page.rows().get(0).submissionId());
        verify(mapper).countWorkspaceRounds(query);
        verify(mapper).workspaceRounds(query);
    }

    @Test
    void rejectsForeignMembersAndOwnLegacyTasksBeforeQueryingRounds() {
        login(131, "admin-test-2");
        when(mapper.work("child")).thenReturn(work("130", "task-center/v1"));
        when(mapper.work("legacy")).thenReturn(work("131", "legacy"));
        assertEquals(403, assertThrows(ServiceException.class, () -> workspace.rounds("child", 1, 20)).getCode());
        assertEquals(404, assertThrows(ServiceException.class, () -> workspace.rounds("legacy", 1, 20)).getCode());
        verify(mapper, never()).countWorkspaceRounds(any());
        verify(mapper, never()).workspaceRounds(any());
    }

    private static TaskCenterRows.Work work(String owner, String protocol) {
        var work = new TaskCenterRows.Work();
        work.ownerUserId = owner;
        work.protocolVersion = protocol;
        return work;
    }

    private static void login(long id, String name) {
        var user = new SysUser(id);
        user.setUserName(name);
        var login = new LoginUser(id, 1L, user, Set.of("knowledge:client:query"));
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(login, null, List.of()));
    }
}
