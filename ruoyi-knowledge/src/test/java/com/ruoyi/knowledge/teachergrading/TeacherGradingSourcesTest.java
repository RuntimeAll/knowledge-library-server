package com.ruoyi.knowledge.teachergrading;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.ruoyi.common.core.domain.entity.SysUser;
import com.ruoyi.common.core.domain.model.LoginUser;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.mapper.TeacherGradingSourceMapper;
import com.ruoyi.knowledge.taskcenter.TaskCenterAccess;
import com.ruoyi.knowledge.teachergrading.TeacherGradingSourceModels.Source;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.io.Resources;
import org.apache.ibatis.mapping.ParameterMapping;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

class TeacherGradingSourcesTest {
    private static final String HASH = "a".repeat(64);
    private static final Source CURRENT = new Source("task-1", "示例批改", "result-2", 2, HASH, 1000, 1100);
    private final TeacherGradingSourceMapper mapper = mock(TeacherGradingSourceMapper.class);

    @AfterEach
    void logout() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void listAndSaveUseTheLoggedInOwnerAndRejectTheBoundWorker() {
        TeacherGradingSources service = sources("");
        login(3L, "admin-test");
        when(mapper.list("3")).thenReturn(List.of(CURRENT));
        when(mapper.lockConfirmed("3", "task-1")).thenReturn(CURRENT);
        assertEquals(List.of(CURRENT), service.list(1, 20).rows());
        service.requireConfirmed("task-1", "result-2", 2, HASH);

        login(4L, "admin-test-2");
        assertTrue(service.list(1, 20).rows().isEmpty());
        error(404, () -> service.requireConfirmed("task-1", "result-2", 2, HASH));
        verify(mapper).list("3");
        verify(mapper).list("4");
        verify(mapper).lockConfirmed("3", "task-1");
        verify(mapper).lockConfirmed("4", "task-1");

        TeacherGradingSources worker = sources("admin-test-2");
        error(403, () -> worker.list(1, 20));
        error(403, () -> worker.requireConfirmed("task-1", "result-2", 2, HASH));
        verifyNoMoreInteractions(mapper);
    }

    @Test
    void rejectsStaleResultVersionAndDigestUsingTheSameScopedCurrentResultAsTheList() throws Exception {
        login(3L, "admin-test");
        TeacherGradingSources service = sources("");
        when(mapper.lockConfirmed("3", "task-1")).thenReturn(CURRENT);
        error(409, () -> service.requireConfirmed("task-1", "result-1", 2, HASH));
        error(409, () -> service.requireConfirmed("task-1", "result-2", 1, HASH));
        error(409, () -> service.requireConfirmed("task-1", "result-2", 2, "b".repeat(64)));
        error(400, () -> service.requireConfirmed("task-1", "result-2", null, HASH));
        error(400, () -> service.requireConfirmed("task-1", "result-2", 2, "not-a-digest"));

        String resource = "mapper/knowledge/TeacherGradingSourceMapper.xml";
        Configuration configuration = new Configuration();
        try (InputStream input = Resources.getResourceAsStream(resource)) {
            new XMLMapperBuilder(input, configuration, resource, configuration.getSqlFragments()).parse();
        }
        String prefix = TeacherGradingSourceMapper.class.getName() + ".";
        for (String method : List.of("list", "lockConfirmed")) {
            var statement = configuration.getMappedStatement(prefix + method);
            var bound = statement.getBoundSql(Map.of("owner", "3", "taskId", "task-1"));
            boolean lock = method.equals("lockConfirmed");
            assertEquals(lock ? List.of("owner", "taskId") : List.of("owner"),
                    bound.getParameterMappings().stream().map(ParameterMapping::getProperty).toList());
            String sql = bound.getSql().replaceAll("\\s+", "");
            assertTrue(sql.contains("w.owner_user_id=?"));
            assertTrue(sql.contains("w.protocol_version='task-center/v1'"));
            assertTrue(sql.contains("w.task_type='GRADING'"));
            assertTrue(sql.contains("w.lifecycle_state='COMPLETED'"));
            assertTrue(sql.contains("r.id=w.current_result_id"));
            assertTrue(sql.contains("r.work_order_id=w.id"));
            assertTrue(sql.contains("r.submission_id=w.current_submission_id"));
            assertTrue(sql.contains("r.execution_id=w.current_execution_id"));
            assertEquals(lock, sql.endsWith("w.id=?FORUPDATE"));
            assertFalse(sql.substring(0, sql.indexOf("FROM")).contains("manifest_json"));
        }
    }

    private TeacherGradingSources sources(String worker) {
        var beans = new DefaultListableBeanFactory();
        beans.registerSingleton("taskCenterAccess", new TaskCenterAccess(worker, "admin-test", "test", "", "", ""));
        return new TeacherGradingSources(mapper, beans.getBeanProvider(TaskCenterAccess.class));
    }

    private static void login(long owner, String username) {
        SysUser user = new SysUser(owner);
        user.setUserName(username);
        var principal = new LoginUser(owner, null, user, Set.of("knowledge:question:list", "knowledge:client:query"));
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, List.of()));
    }

    private static void error(int code, Runnable action) {
        assertEquals(code, assertThrows(ServiceException.class, action::run).getCode());
    }
}
