package com.ruoyi.knowledge.clienttask;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.ruoyi.common.core.domain.entity.SysUser;
import com.ruoyi.common.core.domain.model.LoginUser;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.clienttask.mapper.ClientTaskMapper;
import com.ruoyi.knowledge.layout.KbExperienceApplicabilityService;
import com.ruoyi.knowledge.review.KbReviewService;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.support.TransactionTemplate;

/** Real MySQL row races. The fixture is created by the root's isolated migration runner. */
@EnabledIfEnvironmentVariable(named="KB_CLIENT_TASK_TEST_JDBC_URL", matches=".+")
class ClientTaskMysqlTest {
    ClientTaskMapper mapper;
    ClientTaskSubmissionService submissions;
    ClientTaskExecutionService executions;
    ClientTaskQueryService queries;
    TransactionTemplate transactions;
    JdbcTemplate jdbc;
    long ownerId;
    String ownerName;
    @BeforeEach void setup() throws Exception {
        String url = System.getenv("KB_CLIENT_TASK_TEST_JDBC_URL");
        assertTrue(url.matches("jdbc:mysql://127\\.0\\.0\\.1:13308/prd100_tasks_[A-Za-z0-9_]+(?:\\?.*)?"), "isolated schema required");
        var data = new DriverManagerDataSource(url, "root", ""); jdbc = new JdbcTemplate(data);
        var factory = new SqlSessionFactoryBean(); factory.setDataSource(data);
        var configuration = new org.apache.ibatis.session.Configuration(); configuration.setMapUnderscoreToCamelCase(false);
        factory.setConfiguration(configuration);
        factory.setMapperLocations(new ClassPathResource("mapper/knowledge/clienttask/ClientTaskMapper.xml"));
        mapper = new SqlSessionTemplate(factory.getObject()).getMapper(ClientTaskMapper.class);
        var manager = new DataSourceTransactionManager(data); transactions = new TransactionTemplate(manager);
        var validator = new ClientTaskInputValidator(mapper, mock(KbExperienceApplicabilityService.class));
        submissions = new ClientTaskSubmissionService(mapper, validator, manager);
        ownerId = System.nanoTime(); ownerName = "task-test-" + ownerId;
        executions = new ClientTaskExecutionService(mapper, new ClientTaskResultService(mapper, mock(KbReviewService.class), org.mockito.Mockito.mock(com.ruoyi.knowledge.productlibrary.ProductLibraryRegistrar.class)), ownerName, ownerName, 30, "isolated-client-test-secret-not-production");
        queries = new ClientTaskQueryService(mapper); login();
    }
    @AfterEach void clear() { SecurityContextHolder.clearContext(); }
    @Test void sameKeyIsRecoveredBeforeCurrentRevisionChecksAndRowsSurviveServiceRecreation() {
        var request = submit("key-a", null, null); var accepted = submissions.submit(request);
        assertTrue(submissions.submit(request).reused()); assertEquals(1, queries.list(1, 1).total());
        var changed = submit("key-b", accepted.workOrderId(), 1); var newer = submissions.submit(changed);
        assertEquals(2, newer.revision()); assertEquals("SUPERSEDED", mapper.execution(accepted.executionId()).state);
        assertEquals(accepted.submissionId(), submissions.submit(request).submissionId());
        assertThrows(ServiceException.class, () -> submissions.submit(submit("key-c", accepted.workOrderId(), 1)));
        var recreated = new ClientTaskQueryService(mapper); assertEquals(2, recreated.detail(accepted.workOrderId()).revision());
        login(ownerId + 1, "other"); assertEquals(0, recreated.list(1, 10).total());
        assertThrows(ServiceException.class, () -> recreated.detail(accepted.workOrderId()));
    }
    @Test void concurrentClaimHasExactlyOneLeaseAndAnotherExecutorCannotStealExpiredWork() throws Exception {
        var accepted = submissions.submit(submit("claim", null, null));
        var start = new CountDownLatch(1); var pool = Executors.newFixedThreadPool(2);
        try {
            var a = pool.submit(() -> { login(); start.await(); return transactions.execute(s -> executions.claim(new ClientTaskModels.Claim("host-a", List.of("PRACTICE")))); });
            var b = pool.submit(() -> { login(); start.await(); return transactions.execute(s -> executions.claim(new ClientTaskModels.Claim("host-b", List.of("PRACTICE")))); });
            start.countDown(); var first = a.get(); var second = b.get();
            assertNotEquals(first == null, second == null); var winner = first == null ? second : first;
            jdbc.update("UPDATE kb_client_execution SET lease_until=1 WHERE id=?", accepted.executionId());
            assertNull(transactions.execute(s -> executions.claim(new ClientTaskModels.Claim("host-c", List.of("PRACTICE")))));
            assertThrows(ServiceException.class, () -> transactions.execute(s -> executions.heartbeat(accepted.executionId(), winner.lease())));
            var recovered = transactions.execute(s -> executions.recover(accepted.executionId(), winner.lease()));
            assertEquals(winner.lease().epoch(), recovered.lease().epoch()); assertTrue(recovered.leaseUntil() > System.currentTimeMillis());
        } finally { pool.shutdownNow(); }
    }
    @Test void duplicateGapTerminalAndStaleEpochAreFencedWithoutPersistingLeaseSecret() {
        var accepted = submissions.submit(submit("events", null, null));
        var assignment = transactions.execute(s -> executions.claim(new ClientTaskModels.Claim("host-a", List.of("PRACTICE"))));
        var gap = event(assignment, "gap", 2, "PROGRESS");
        assertThrows(ServiceException.class, () -> transactions.execute(s -> executions.event(accepted.executionId(), gap)));
        var first = event(assignment, "first", 1, "PROGRESS");
        assertEquals("APPLIED", transactions.execute(s -> executions.event(accepted.executionId(), first)).decision());
        assertEquals("DUPLICATE", transactions.execute(s -> executions.event(accepted.executionId(), first)).decision());
        String stored = jdbc.queryForObject("SELECT payload_json FROM kb_client_execution_event WHERE execution_id=?", String.class, accepted.executionId());
        assertFalse(stored.contains(assignment.lease().leaseToken()));
        var terminal = event(assignment, "failed", 2, "FAILED");
        transactions.execute(s -> executions.event(accepted.executionId(), terminal));
        assertThrows(ServiceException.class, () -> transactions.execute(s -> executions.event(accepted.executionId(), event(assignment, "late", 3, "PROGRESS"))));
        submissions.submit(submit("new-input", accepted.workOrderId(), 1));
        assertThrows(ServiceException.class, () -> transactions.execute(s -> executions.heartbeat(accepted.executionId(), assignment.lease())));
        assertEquals("QUEUED", queries.detail(accepted.workOrderId()).status());
    }
    @Test void lostClaimResponseCanBeRecoveredBySameExecutorWithoutRotatingLease() {
        var accepted = submissions.submit(submit("claim-response-lost", null, null));
        var first = transactions.execute(s -> executions.claim(new ClientTaskModels.Claim("process-unique", List.of("PRACTICE"))));
        var retried = transactions.execute(s -> executions.claim(new ClientTaskModels.Claim("process-unique", List.of("PRACTICE"))));
        assertEquals(first.executionId(), retried.executionId()); assertEquals(first.lease(), retried.lease());
        assertEquals(first.leaseUntil(), retried.leaseUntil());
        assertNull(transactions.execute(s -> executions.claim(new ClientTaskModels.Claim("other-process", List.of("PRACTICE")))));
        jdbc.update("UPDATE kb_client_execution SET lease_until=1 WHERE id=?", accepted.executionId());
        assertThrows(ServiceException.class, () -> transactions.execute(s -> executions.claim(new ClientTaskModels.Claim("process-unique", List.of("PRACTICE")))));
        var recovered = transactions.execute(s -> executions.recover(first.executionId(), first.lease()));
        assertEquals(first.lease(), recovered.lease()); assertTrue(recovered.leaseUntil() > System.currentTimeMillis());
    }
    @Test void unknownCompletionReferencesAreNotRecordedAsSuccessfulResults() {
        var accepted = submissions.submit(submit("bad-result", null, null));
        var assignment = transactions.execute(s -> executions.claim(new ClientTaskModels.Claim("host", List.of("PRACTICE"))));
        var completion = new ClientTaskModels.Completion("untrusted", 1, List.of("9223372036854770000"), List.of(), List.of());
        var event = new ClientTaskModels.Event(assignment.lease(), "complete", 1, "COMPLETED", "", completion);
        assertThrows(ServiceException.class, () -> transactions.execute(s -> executions.event(accepted.executionId(), event)));
        assertEquals("RUNNING", queries.detail(accepted.workOrderId()).status()); assertTrue(queries.detail(accepted.workOrderId()).results().isEmpty());
    }
    ClientTaskModels.Submit submit(String key, String work, Integer revision) {
        var config = new ClientTaskModels.Config("client-make/v1", "PRACTICE", "", "test tasks", "MATH", "STANDARD",
                new ClientTaskModels.Templates(null, null), true, List.of(), "", new ClientTaskModels.ModeOptions(2, 1, null, null, null, null));
        return new ClientTaskModels.Submit(key, config, work, revision);
    }
    ClientTaskModels.Event event(ClientTaskModels.Assignment a, String key, long sequence, String type) {
        return new ClientTaskModels.Event(a.lease(), key, sequence, type, "status", null);
    }
    void login() { login(ownerId, ownerName); }
    static void login(long id, String name) {
        var user = new SysUser(); user.setUserId(id); user.setUserName(name);
        var principal = new LoginUser(id, null, user, Set.of());
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(principal, null, List.of()));
    }
}
