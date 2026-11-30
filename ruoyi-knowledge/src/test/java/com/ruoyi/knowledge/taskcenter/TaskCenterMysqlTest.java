package com.ruoyi.knowledge.taskcenter;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.common.core.domain.entity.SysUser;
import com.ruoyi.common.core.domain.model.LoginUser;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.storage.IKbAssetService;
import com.ruoyi.knowledge.taskcenter.mapper.TaskCenterMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.support.TransactionTemplate;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

/** Real SQL, row locks and rollback against the explicitly provisioned empty local schema only. */
@EnabledIfSystemProperty(named="prd101.local-fixture", matches=".+")
class TaskCenterMysqlTest {
    com.ruoyi.knowledge.clienttask.mapper.ClientTaskMapper legacyMapper;
    TaskCenterMapper mapper; TaskCenterTaskService tasks; TaskCenterExecutionService worker; TaskCenterDraftService drafts; TaskCenterContinuationService continuations; TaskCenterHistoryService history; TransactionTemplate tx;
    org.springframework.jdbc.core.JdbcTemplate jdbc;
    QueryCounter queryCounter;
    TaskCenterInputService inputs;
    static final long OWNER_ID = 900101L;
    static final String OWNER = "prd101-sql-owner";
    final String prefix = "p101sql-" + UUID.randomUUID();
    @BeforeEach void connectIsolatedFixture() throws Exception {
        var data = JSON.parseObject(Files.readString(Path.of(System.getProperty("prd101.local-fixture")))).getJSONObject("mysql");
        assertEquals("127.0.0.1", data.getString("host")); assertEquals(13308, data.getIntValue("port")); assertEquals("prd101_p0_20261109", data.getString("database"));
        var source = new DriverManagerDataSource("jdbc:mysql://127.0.0.1:13308/prd101_p0_20261109?useSSL=false&serverTimezone=UTC", data.getString("username"), data.getString("password"));
        var factory = new SqlSessionFactoryBean(); factory.setDataSource(source); queryCounter = new QueryCounter(); factory.setPlugins(queryCounter); factory.setMapperLocations(new ClassPathResource("mapper/knowledge/taskcenter/TaskCenterMapper.xml"), new ClassPathResource("mapper/knowledge/clienttask/ClientTaskMapper.xml"));
        mapper = new SqlSessionTemplate(factory.getObject()).getMapper(TaskCenterMapper.class); legacyMapper = new SqlSessionTemplate(factory.getObject()).getMapper(com.ruoyi.knowledge.clienttask.mapper.ClientTaskMapper.class); tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        jdbc = new org.springframework.jdbc.core.JdbcTemplate(source);
        jdbc.update("INSERT IGNORE INTO sys_user(user_id,user_name,nick_name,user_type,status,del_flag) VALUES(?,?,?,'00','0','0')", OWNER_ID, OWNER, "PRD101 SQL隔离");
        assertEquals(OWNER, jdbc.queryForObject("SELECT user_name FROM sys_user WHERE user_id=?", String.class, OWNER_ID));
        var access = new TaskCenterAccess("prd101-worker", OWNER, "prd101-mac-test"); var validation = new TaskCenterValidation(mapper, new TaskCenterCatalog(), mock(com.ruoyi.knowledge.productlibrary.mapper.ProductLibraryMapper.class), mock(com.ruoyi.knowledge.mapper.KbLayoutMapper.class));
        tasks = new TaskCenterTaskService(mapper, access, validation, new DataSourceTransactionManager(source)); continuations = new TaskCenterContinuationService(mapper, tasks, access, validation); inputs = new TaskCenterInputService(mapper, access); worker = new TaskCenterExecutionService(mapper, access, tasks, validation, mock(IKbAssetService.class), continuations, inputs, "local-test-secret-minimum-32-characters", 120, "");
        drafts = new TaskCenterDraftService(mapper, access, validation, worker, 120, new DataSourceTransactionManager(source));
        history = new TaskCenterHistoryService(mapper, access);
        // Fence only this test family's prior incomplete fixture records; retain all data and real E2E tasks.
        for (var row : jdbc.queryForList("SELECT id,owner_user_id,owner_username FROM kb_client_work_order WHERE owner_user_id=? AND display_title LIKE 'p101sql-%' AND lifecycle_state<>'TERMINATED'", String.valueOf(OWNER_ID))) {
            login(Long.parseLong(String.valueOf(row.get("owner_user_id"))), String.valueOf(row.get("owner_username"))); var work = tasks.get(String.valueOf(row.get("id")));
            tx.execute(status -> tasks.terminate(work.taskId(), new TaskCenterModels.Terminate("test-fixture-fence", work.rowVersion(), "仅封口测试家族上轮未完成fixture")));
        }
        for (var row : jdbc.queryForList("SELECT id,owner_user_id,draft_revision FROM kb_client_task_draft WHERE owner_user_id=? AND create_operation_key LIKE 'p101sql-%' AND state<>'CLOSED'", String.valueOf(OWNER_ID))) {
            long uid = Long.parseLong(String.valueOf(row.get("owner_user_id"))); login(uid, uid == 1 ? "admin" : OWNER);
            tx.execute(status -> drafts.close(String.valueOf(row.get("id")), new TaskCenterModels.DraftClose("test-fixture-fence", Integer.parseInt(String.valueOf(row.get("draft_revision"))), "测试fixture封口")));
        }
        owner();
    }
    TaskCenterModels.Spec spec(String text) {
        return TaskCenterModels.Spec.fromJson(JSONObject.of("type", "adhoc", "taskType", "ADHOC", "title", prefix,
                "requirements", text, "parameters", new JSONObject(), "taskTemplateRef", null, "attachments", List.of(),
                "deliverables", List.of(JSONObject.of("key", "report", "kind", "STRUCTURED", "role", "REPORT", "format", "json"))));
    }
    TaskCenterModels.Receipt submit() { owner(); return tx.execute(s -> tasks.submit(new TaskCenterModels.Submit("task-center/v1", prefix, "WEB_FUNCTION", null, spec("初版")))); }
    TaskCenterModels.Assignment claim() { mac(); return tx.execute(s -> worker.claim(new TaskCenterModels.Claim("prd101-mac-test", List.of("TASK_EXECUTION", "DRAFT_TRIAGE"), List.of(new TaskCenterModels.Capability("generic", "1", List.of("ADHOC"))), "task-center/v1"))); }
    TaskCenterModels.ResultRequest result(TaskCenterModels.Assignment assignment) {
        var payload = (TaskCenterModels.TaskPayload) assignment.payload();
        var resolution = JSONObject.of("requestedRef", null, "resolution", "generic", "template", null, "probeKeys", new JSONObject(), "reason", "无模板通用执行");
        var resolved = JSONObject.of("inputEnvelope", payload.inputEnvelope(), "resolvedSpec", payload.inputEnvelope().get("spec"), "templateResolution", resolution, "handlerRef", JSONObject.of("skillId", "generic", "skillVersion", "1"));
        var progress = new TaskCenterModels.Progress(prefix+":resolved", "1", assignment.lease(), payload.inputHash(), hash(resolved), "INPUT_RESOLVED", "测试解析", resolved);
        mac(); tx.execute(s -> worker.progress(assignment.assignmentId(), progress));
        var manifest = TaskCenterModels.Manifest.fromJson(JSONObject.of("schemaVersion", "task-manifest/v1", "files", List.of(), "knowledgeReceipt", JSONObject.of("questionIds", List.of(), "sourceIds", List.of(), "structuredContent", JSONObject.of("report", "真实SQL验收")), "templateResolution", resolution,
                "selfCheck", JSONObject.of("status", "NOT_CHECKED", "reason", "仅核验协议与事务，不做教学判定", "checks", List.of(), "evidenceAssetIds", List.of())));
        return new TaskCenterModels.ResultRequest(prefix+":result", "2", assignment.lease(), payload.inputHash(), hash(resolved), manifest, hash(manifest.raw()));
    }
    @Test void immutableResultReworkOriginalReceiptAndTerminationFence() {
        var initial = submit(); var repeated = tx.execute(s -> tasks.submit(new TaskCenterModels.Submit("task-center/v1", prefix, "WEB_FUNCTION", null, spec("初版")))); assertEquals(initial, repeated);
        var assignment = claim(); assertThrows(ServiceException.class, this::claim);
        assertEquals(assignment, tx.execute(status -> worker.current("prd101-mac-test")));
        assertEquals(assignment.leaseUntil(), mapper.execution(assignment.assignmentId()).leaseUntil);
        owner(); assertThrows(ServiceException.class, () -> worker.current("prd101-mac-test")); mac();
        assertThrows(ServiceException.class, () -> worker.current("wrong-executor"));
        var request = result(assignment); var returned = tx.execute(s -> worker.result(assignment.assignmentId(), request)); assertEquals("AWAITING_CONFIRMATION", returned.state());
        assertEquals(returned, tx.execute(s -> worker.result(assignment.assignmentId(), request)));
        owner(); var view = tasks.get(initial.taskId());
        var feedback = tx.execute(s -> tasks.feedback(initial.taskId(), new TaskCenterModels.Feedback(prefix+":feedback", view.rowVersion(), "仅记录，不自动重做", returned.resultId()))); assertNotNull(feedback.feedbackId());
        var rework = new TaskCenterModels.Rework(prefix+":rework", feedback.rowVersion(), returned.resultId(), returned.resultVersion(), request.manifestHash(), spec("回调完整新规格"), List.of(feedback.feedbackId()), "继续改");
        var revised = tx.execute(s -> tasks.rework(initial.taskId(), rework)); assertEquals("RUNNING", revised.state()); assertNotEquals(initial.submissionId(), revised.submissionId());
        assertEquals(2, mapper.execution(revised.executionId()).attemptNo); assertEquals(1, mapper.result(returned.resultId()).resultVersion);
        assertEquals("初版", object(mapper.submission(initial.submissionId()).configJson).getString("requirements"));
        assertFalse(array(mapper.submission(revised.submissionId()).feedbackSnapshotJson).isEmpty());
        assertEquals(revised, tx.execute(s -> tasks.rework(initial.taskId(), rework)));
        var second = claim(); var late = result(second); owner(); var current = tasks.get(initial.taskId());
        tx.execute(s -> tasks.terminate(initial.taskId(), new TaskCenterModels.Terminate(prefix+":terminate", current.rowVersion(), "测试终止")));
        mac(); assertThrows(ServiceException.class, () -> tx.execute(s -> worker.result(second.assignmentId(), late)));
        owner(); assertEquals("TERMINATED", tasks.get(initial.taskId()).state()); assertEquals(1, tasks.results(initial.taskId(),1,10).total());
        login(9999, "other-owner"); assertThrows(ServiceException.class, () -> tasks.get(initial.taskId())); mac(); assertThrows(ServiceException.class, () -> tasks.confirm(initial.taskId(), new TaskCenterModels.Confirm(prefix+":forbidden", "1", returned.resultId(), 1, request.manifestHash())));
    }
    @Test void confirmAndReworkSameVersionOnlyOneCommitsAndRollbackLeavesNoOrphans() throws Exception {
        var task = submit(); var assignment = claim(); var request = result(assignment); var result = tx.execute(s -> worker.result(assignment.assignmentId(), request)); owner(); var snapshot = tasks.get(task.taskId());
        var latch = new CountDownLatch(1); var pool = Executors.newFixedThreadPool(2); var success = new AtomicInteger(); var conflict = new AtomicInteger();
        var confirm = new TaskCenterModels.Confirm(prefix+":confirm", snapshot.rowVersion(), result.resultId(), result.resultVersion(), request.manifestHash());
        var rework = new TaskCenterModels.Rework(prefix+":race-rework", snapshot.rowVersion(), result.resultId(), result.resultVersion(), request.manifestHash(), spec("并发回调"), List.of(), "并发测试");
        var futures = List.of(pool.submit(() -> race(latch, success, conflict, () -> tasks.confirm(task.taskId(), confirm))), pool.submit(() -> race(latch, success, conflict, () -> tasks.rework(task.taskId(), rework))));
        latch.countDown(); for (var future : futures) { future.get(10, TimeUnit.SECONDS); } pool.shutdown(); assertEquals(1, success.get()); assertEquals(1, conflict.get());
        owner(); var current = tasks.get(task.taskId()); assertEquals(1, tasks.results(task.taskId(),1,10).total());
        assertThrows(IllegalStateException.class, () -> tx.execute(s -> { tasks.terminate(task.taskId(), new TaskCenterModels.Terminate(prefix+":rollback", current.rowVersion(), "回滚测试")); throw new IllegalStateException("force rollback"); }));
        assertEquals(current.rowVersion(), tasks.get(task.taskId()).rowVersion()); assertNull(mapper.action(task.taskId(), "USER", String.valueOf(OWNER_ID), prefix+":rollback"));
        tx.execute(s -> tasks.terminate(task.taskId(), new TaskCenterModels.Terminate(prefix+":cleanup", current.rowVersion(), "测试已结束")));
    }
    @Test void concurrentFirstSubmitSameKeyReturnsSingleOriginalReceipt() throws Exception {
        var pool = Executors.newFixedThreadPool(2); var latch = new CountDownLatch(1);
        var request = new TaskCenterModels.Submit("task-center/v1", prefix, "WEB_FUNCTION", null, spec("同键并发首次提交"));
        java.util.concurrent.Callable<TaskCenterModels.Receipt> call = () -> { owner(); latch.await(); return tasks.submit(request); };
        var one = pool.submit(call); var two = pool.submit(call); latch.countDown();
        var a = one.get(10, TimeUnit.SECONDS); var b = two.get(10, TimeUnit.SECONDS); pool.shutdown(); assertEquals(a, b);
        owner(); assertEquals(a, tasks.submissionOperation(prefix));
        assertEquals(1, tasks.list(1, 20, null, null, null, prefix).total());
        assertThrows(ServiceException.class, () -> tasks.submit(new TaskCenterModels.Submit("task-center/v1", prefix, "WEB_FUNCTION", null, spec("同键不同规格"))));
        var terminated = tx.execute(status -> tasks.terminate(a.taskId(), new TaskCenterModels.Terminate(prefix+":cleanup", a.rowVersion(), "测试结束")));
        var reassign = new TaskCenterModels.Reassign(prefix+":reassign", terminated.rowVersion(), "显式重派", spec("新任务"));
        var child = tx.execute(status -> tasks.reassign(a.taskId(), reassign)); assertNotNull(child.newTaskId());
        assertEquals(a.taskId(), mapper.work(child.newTaskId()).parentTaskId); assertEquals("TERMINATED", tasks.get(a.taskId()).state());
        var childView = tasks.get(child.newTaskId()); tx.execute(status -> tasks.terminate(child.newTaskId(), new TaskCenterModels.Terminate(prefix+":child-cleanup", childView.rowVersion(), "测试结束")));
    }
    @Test void legacySubmitThenCanonicalReworkProjectsCurrentFieldsIntoLegacyDetail() {
        owner(); var original = new com.ruoyi.knowledge.clienttask.ClientTaskModels.Config("client-make/v1", "PRACTICE", prefix, "旧版要求", "MATH", "TOPIC",
                new com.ruoyi.knowledge.clienttask.ClientTaskModels.Templates(null, "43"), true, null, "保留旧版选择说明",
                new com.ruoyi.knowledge.clienttask.ClientTaskModels.ModeOptions(10, 20, null, null, null, null));
        var adapter = new TaskCenterLegacyAdapter(tasks, legacyMapper); var query = new com.ruoyi.knowledge.clienttask.ClientTaskQueryService(legacyMapper);
        var legacyReceipt = adapter.submit(new com.ruoyi.knowledge.clienttask.ClientTaskModels.Submit(prefix, original, null, null));
        assertEquals(original, query.detail(legacyReceipt.workOrderId()).configSnapshot());
        mac(); var assignment = tx.execute(status -> worker.claim(new TaskCenterModels.Claim("prd101-mac-test", List.of("TASK_EXECUTION"), List.of(new TaskCenterModels.Capability("practice", "1", List.of("PRACTICE"))), "task-center/v1")));
        assertEquals(legacyReceipt.workOrderId(), ((TaskCenterModels.TaskPayload)assignment.payload()).taskId());
        var returnedRequest = result(assignment); var returned = tx.execute(status -> worker.result(assignment.assignmentId(), returnedRequest));
        owner(); var current = tasks.get(legacyReceipt.workOrderId()); var next = current.specSnapshot();
        next.put("title", prefix + "-current"); next.put("requirements", "新任务中心当前要求");
        next.getJSONObject("parameters").put("exerciseCount", 7); next.getJSONObject("parameters").put("questionsPerExercise", 4);
        next.getJSONObject("parameters").put("subject", "SCIENCE"); next.getJSONObject("parameters").put("exerciseTypeCode", "DAILY_CHECKIN");
        next.put("deliverables", List.of(JSONObject.of("key", "student", "kind", "FILE", "role", "STUDENT", "format", "PDF")));
        var reworked = tx.execute(status -> tasks.rework(current.taskId(), new TaskCenterModels.Rework(prefix+":canonical-rework", current.rowVersion(), returned.resultId(), returned.resultVersion(), returnedRequest.manifestHash(), TaskCenterModels.Spec.fromJson(next), List.of(), "从新任务中心改规格")));
        var legacyDetail = query.detail(current.taskId()); var projected = legacyDetail.configSnapshot();
        assertEquals(2, legacyDetail.revision()); assertEquals(reworked.submissionId(), legacyDetail.currentSubmissionId());
        assertEquals(prefix + "-current", projected.title()); assertEquals("新任务中心当前要求", projected.requirements()); assertEquals("SCIENCE", projected.subject()); assertEquals("DAILY_CHECKIN", projected.exerciseTypeCode());
        assertEquals(7, projected.modeOptions().copyCount()); assertEquals(4, projected.modeOptions().questionsPerCopy()); assertFalse(projected.includeAnswer());
        assertEquals("保留旧版选择说明", projected.selectionNote()); assertEquals("43", projected.templates().taskRuleVersionId()); assertNull(projected.templates().layoutVersionId()); assertNull(projected.attachments()); assertNull(projected.modeOptions().studentLabel());
        assertEquals("旧版要求", object(mapper.submission(legacyReceipt.submissionId()).configJson).getString("requirements"));
        tx.execute(status -> tasks.terminate(current.taskId(), new TaskCenterModels.Terminate(prefix+":cleanup", reworked.rowVersion(), "隔离回归结束")));
    }
    @Test void originalRequestHashSurvivesRepeatedPostLookupAndLaterStateChanges() {
        var submitted = submit(); owner(); var persisted = mapper.submission(submitted.submissionId()).requestHash;
        assertNotNull(persisted); assertEquals(persisted, submitted.requestHash());
        var originalRequest = new TaskCenterModels.Submit("task-center/v1", prefix, "WEB_FUNCTION", null, spec("初版"));
        assertEquals(persisted, tasks.submit(originalRequest).requestHash()); assertEquals(persisted, tasks.submissionOperation(prefix).requestHash());
        assertEquals(persisted, tasks.operation(submitted.taskId(), prefix).requestHash());
        var termination = new TaskCenterModels.Terminate(prefix+":stop", submitted.rowVersion(), "独立SQL回归终止");
        var stopped = tx.execute(status -> tasks.terminate(submitted.taskId(), termination));
        var commandHash = mapper.action(submitted.taskId(), "USER", String.valueOf(OWNER_ID), termination.operationKey()).requestHash;
        assertEquals(commandHash, stopped.requestHash()); assertNotEquals(persisted, commandHash);
        assertEquals(stopped, tx.execute(status -> tasks.terminate(submitted.taskId(), termination)));
        assertEquals(stopped, tasks.operation(submitted.taskId(), termination.operationKey()));
        assertEquals(persisted, tasks.submit(originalRequest).requestHash()); assertEquals(persisted, tasks.submissionOperation(prefix).requestHash());
        assertEquals(persisted, tasks.operation(submitted.taskId(), prefix).requestHash()); assertEquals("TERMINATED", tasks.get(submitted.taskId()).state());
    }
    void race(CountDownLatch latch, AtomicInteger success, AtomicInteger conflict, Runnable operation) {
        try { owner(); latch.await(); tx.execute(s -> { operation.run(); return null; }); success.incrementAndGet(); }
        catch (ServiceException ex) { conflict.incrementAndGet(); } catch (InterruptedException ex) { Thread.currentThread().interrupt(); throw new IllegalStateException(ex); }
    }
    @Test void draftOldRoundReplayLateResolutionAndSharedInflightAreFenced() {
        owner(); var created = tx.execute(s -> drafts.create(new TaskCenterModels.DraftCreate(prefix, null, null)));
        var firstRequest = new TaskCenterModels.DraftMessage(prefix+":message", created.draftRevision(), "帮我写报告", null);
        var pending = tx.execute(s -> drafts.message(created.draftId(), firstRequest)); var assignment = claim(); assertEquals("DRAFT_TRIAGE", assignment.kind());
        var payload = (TaskCenterModels.DraftPayload) assignment.payload(); owner(); var newer = tx.execute(s -> drafts.message(created.draftId(), new TaskCenterModels.DraftMessage(prefix+":message2", pending.draftRevision(), "报告要更详细", null)));
        mac(); var late = new TaskCenterModels.DraftResolution(prefix+":late", "1", assignment.lease(), payload.draftRevision(), payload.requestHash(), "ADHOC", spec("旧建议").raw(), null, null);
        assertThrows(ServiceException.class, () -> tx.execute(s -> drafts.resolve(created.draftId(), late)));
        owner(); assertEquals(pending, tx.execute(s -> drafts.message(created.draftId(), firstRequest)));
        var active = claim(); assertEquals(active, tx.execute(status -> worker.current("prd101-mac-test"))); var payload2 = (TaskCenterModels.DraftPayload) active.payload(); assertThrows(ServiceException.class, this::claim);
        var resolve = new TaskCenterModels.DraftResolution(prefix+":resolve", "1", active.lease(), payload2.draftRevision(), payload2.requestHash(), "ADHOC", spec("新建议").raw(), null, null);
        var proposal = tx.execute(s -> drafts.resolve(created.draftId(), resolve)); assertEquals("PROPOSED", proposal.state());
        owner(); var submitted = tx.execute(s -> tasks.submit(new TaskCenterModels.Submit("task-center/v1", prefix+":chat", "WEB_CHAT", new TaskCenterModels.DraftRef(proposal.draftId(), proposal.draftRevision(), proposal.proposalHash(), proposal.rowVersion()), spec("用户编辑后的最终规格"))));
        assertEquals("CLOSED", drafts.get(created.draftId()).state()); assertEquals("用户编辑后的最终规格", tasks.get(submitted.taskId()).specSnapshot().getString("requirements"));
        tx.execute(s -> tasks.terminate(submitted.taskId(), new TaskCenterModels.Terminate(prefix+":cleanup", submitted.rowVersion(), "测试结束")));
    }
    @Test void pendingContinuationAddsOnlyNewReferencesAndRollsBackAsOneRound() {
        var initial = submit(); String original = mapper.submission(initial.submissionId()).configJson;
        String assetId = fixtureAsset("reference");
        var command = new TaskCenterModels.Continue(prefix+":continue", initial.rowVersion(), "保留初版，补充一页",
                List.of(new TaskCenterModels.InputAsset(assetId, 1, "新增参考")));
        assertThrows(IllegalStateException.class, () -> tx.execute(status -> {
            continuations.continueTask(initial.taskId(), command); throw new IllegalStateException("force rollback");
        }));
        assertEquals(1, mapper.countRounds(initial.taskId())); assertEquals("QUEUED", mapper.execution(initial.executionId()).state);
        var next = tx.execute(status -> continuations.continueTask(initial.taskId(), command));
        assertEquals("PENDING", next.state()); assertNotEquals(initial.submissionId(), next.submissionId());
        assertEquals("SUPERSEDED", mapper.execution(initial.executionId()).state); assertEquals(2, mapper.execution(next.executionId()).attemptNo);
        assertEquals(original, mapper.submission(initial.submissionId()).configJson);
        assertEquals(next, tx.execute(status -> continuations.continueTask(initial.taskId(), command)));
        assertEquals(next, tasks.operation(initial.taskId(), command.operationKey()));
        var current = tasks.get(initial.taskId()); assertEquals(2, current.revision()); assertFalse(current.confirmationAvailable());
        assertEquals(assetId, current.specSnapshot().getJSONArray("attachments").getJSONObject(0).getString("assetId"));
        assertThrows(ServiceException.class, () -> tx.execute(status -> continuations.continueTask(initial.taskId(),
                new TaskCenterModels.Continue(command.operationKey(), command.expectedRowVersion(), "同键不同要求", command.attachments()))));
        assertThrows(ServiceException.class, () -> tx.execute(status -> continuations.continueTask(initial.taskId(),
                new TaskCenterModels.Continue(prefix+":empty", current.rowVersion(), "  ", List.of()))));
        assertThrows(ServiceException.class, () -> tx.execute(status -> continuations.continueTask(initial.taskId(),
                new TaskCenterModels.Continue(prefix+":duplicate", current.rowVersion(), null, command.attachments()))));
        assertThrows(ServiceException.class, () -> tx.execute(status -> continuations.continueTask(initial.taskId(),
                new TaskCenterModels.Continue(prefix+":order", current.rowVersion(), null,
                        List.of(new TaskCenterModels.InputAsset(fixtureAsset("another"), 2, null))))));
        assertThrows(ServiceException.class, () -> tx.execute(status -> continuations.continueTask(initial.taskId(),
                new TaskCenterModels.Continue(prefix+":stale", initial.rowVersion(), "过期版本", null))));
        var page = history.rounds(initial.taskId(), 1, 1, null, null); assertEquals(2, page.total()); assertEquals(1, page.rows().size());
        var round = page.rows().get(0); assertEquals(2, round.revision()); assertEquals(hash(round.inputEnvelope()), round.inputHash());
        var continuation = round.inputEnvelope().getJSONArray("feedbackSnapshot").getJSONObject(0).getJSONObject("continuationContext");
        assertEquals(hash(continuation.getJSONObject("context")), continuation.getString("contextHash"));
        assertEquals(initial.submissionId(), continuation.getJSONObject("context").getString("sourceSubmissionId"));
        stop(initial.taskId());
    }
    @Test void awaitingContinuationRetainsPreviousResultButCannotConfirmItsExecution() {
        var initial = submit(); var assigned = claim(); var request = result(assigned);
        var returned = tx.execute(status -> worker.result(assigned.assignmentId(), request)); owner();
        var view = tasks.get(initial.taskId()); assertTrue(view.confirmationAvailable());
        assertTrue(tasks.list(1, 10, null, null, null, prefix).rows().get(0).confirmationAvailable());
        var command = new TaskCenterModels.Continue(prefix+":continue-ready", view.rowVersion(), "按上轮成品调整", null);
        var continued = tx.execute(status -> continuations.continueTask(initial.taskId(), command));
        assertEquals("PENDING", continued.state()); assertEquals(returned.resultId(), continued.resultId());
        var nextView = tasks.get(initial.taskId()); assertFalse(nextView.confirmationAvailable());
        assertEquals(returned.resultId(), nextView.currentResult().resultId());
        assertThrows(ServiceException.class, () -> tx.execute(status -> tasks.confirm(initial.taskId(),
                new TaskCenterModels.Confirm(prefix+":confirm-old", nextView.rowVersion(), returned.resultId(), 1, request.manifestHash()))));
        var next = claim(); var payload = (TaskCenterModels.TaskPayload)next.payload();
        assertEquals(initial.taskId(), payload.historyRef().taskId()); assertNull(payload.historyRef().parentTaskId());
        assertEquals(returned.resultId(), payload.continuationContext().getJSONObject("context").getJSONObject("basedOnResult").getString("resultId"));
        assertEquals(payload.continuationContext(), payload.inputEnvelope().getJSONArray("feedbackSnapshot").getJSONObject(0).getJSONObject("continuationContext"));
        var nextRequest = result(next); tx.execute(status -> worker.result(next.assignmentId(), nextRequest)); owner();
        assertEquals(2, tasks.results(initial.taskId(), 1, 20).total());
        var rounds = history.rounds(initial.taskId(), 2, 1, null, null); assertEquals(2, rounds.total()); assertEquals(1, rounds.rows().get(0).revision());
        assertEquals(returned.resultId(), rounds.rows().get(0).result().resultId()); stop(initial.taskId());
    }
    @Test void runningContinuationIsSingleQueuedIntentAndResultActivationIsAtomic() throws Exception {
        var initial = submit(); var assigned = claim(); owner(); var before = tasks.get(initial.taskId());
        String original = mapper.submission(initial.submissionId()).configJson;
        var one = new TaskCenterModels.Continue(prefix+":queue-one", before.rowVersion(), "第一份下一轮要求", null);
        var two = new TaskCenterModels.Continue(prefix+":queue-two", before.rowVersion(), "第二份竞争要求", null);
        var latch = new CountDownLatch(1); var pool = Executors.newFixedThreadPool(2); var success = new AtomicInteger(); var conflicts = new AtomicInteger();
        var futures = List.of(pool.submit(() -> race(latch, success, conflicts, () -> continuations.continueTask(initial.taskId(), one))),
                pool.submit(() -> race(latch, success, conflicts, () -> continuations.continueTask(initial.taskId(), two))));
        latch.countDown(); for (var future : futures) { future.get(10, TimeUnit.SECONDS); } pool.shutdown();
        assertEquals(1, success.get()); assertEquals(1, conflicts.get()); owner();
        var queued = tasks.get(initial.taskId()); assertEquals("RUNNING", queued.state()); assertEquals(1, queued.revision());
        assertEquals(initial.submissionId(), queued.currentSubmissionId()); assertEquals(original, mapper.submission(initial.submissionId()).configJson);
        assertNotNull(queued.queuedContinuation()); assertEquals(2, queued.queuedContinuation().nextRevision());
        assertNotNull(tasks.list(1, 10, null, null, null, prefix).rows().get(0).queuedContinuation());
        var winning = queued.queuedContinuation().supplement().equals(one.supplement()) ? one : two;
        var queuedReceipt = tasks.operation(initial.taskId(), winning.operationKey());
        assertEquals(queuedReceipt, tx.execute(status -> continuations.continueTask(initial.taskId(), winning)));
        assertThrows(ServiceException.class, () -> tx.execute(status -> continuations.continueTask(initial.taskId(),
                new TaskCenterModels.Continue(prefix+":queue-third", queued.rowVersion(), "第三份要求", null))));
        var request = result(assigned);
        assertThrows(IllegalStateException.class, () -> tx.execute(status -> {
            worker.result(assigned.assignmentId(), request); throw new IllegalStateException("force rollback result activation");
        }));
        assertEquals(0, mapper.countResults(initial.taskId())); assertEquals(1, mapper.countRounds(initial.taskId()));
        assertNotNull(mapper.queuedContinuation(initial.taskId()));
        var receipt = tx.execute(status -> worker.result(assigned.assignmentId(), request)); assertEquals("PENDING", receipt.state());
        assertEquals(receipt, tx.execute(status -> worker.result(assigned.assignmentId(), request))); owner();
        var activated = tasks.get(initial.taskId()); assertEquals(2, activated.revision()); assertNull(activated.queuedContinuation());
        assertFalse(activated.confirmationAvailable()); assertEquals(receipt.resultId(), activated.currentResultId());
        var actions = tasks.events(initial.taskId(), 1, 100).rows();
        assertEquals(1, actions.stream().filter(a -> "CONTINUATION_QUEUED".equals(a.action())).count());
        assertEquals(1, actions.stream().filter(a -> "RESULT_RETURNED".equals(a.action())).count());
        assertEquals(1, actions.stream().filter(a -> "CONTINUATION_ACTIVATED".equals(a.action())).count());
        assertThrows(ServiceException.class, () -> tx.execute(status -> tasks.confirm(initial.taskId(),
                new TaskCenterModels.Confirm(prefix+":old-confirm", activated.rowVersion(), receipt.resultId(), 1, request.manifestHash()))));
        var next = claim(); var payload = (TaskCenterModels.TaskPayload)next.payload();
        assertEquals(hash(payload.inputEnvelope()), payload.inputHash()); assertNotNull(payload.continuationContext());
        assertEquals(winning.supplement(), payload.continuationContext().getJSONObject("context").getString("supplement"));
        mac(); assertThrows(ServiceException.class, () -> tx.execute(status -> worker.failure(assigned.assignmentId(),
                new TaskCenterModels.Failure(prefix+":late", "3", assigned.lease(), request.inputHash(), request.resolvedInputHash(), "LATE", "迟到失败", List.of()))));
        owner(); stop(initial.taskId());
    }
    @Test void terminalContinuationCreatesChildAndWorkerHistoryIsBoundToItsAncestors() {
        var initial = submit(); var assigned = claim(); var request = result(assigned);
        var returned = tx.execute(status -> worker.result(assigned.assignmentId(), request)); owner(); var ready = tasks.get(initial.taskId());
        var confirmed = tx.execute(status -> tasks.confirm(initial.taskId(), new TaskCenterModels.Confirm(prefix+":confirm", ready.rowVersion(), returned.resultId(), 1, request.manifestHash())));
        var command = new TaskCenterModels.Continue(prefix+":child", confirmed.rowVersion(), "沿用已完成成品继续", null);
        var receipt = tx.execute(status -> continuations.continueTask(initial.taskId(), command));
        assertNotNull(receipt.newTaskId()); assertEquals("COMPLETED", tasks.get(initial.taskId()).state());
        assertEquals(receipt, tx.execute(status -> continuations.continueTask(initial.taskId(), command)));
        var child = tasks.get(receipt.newTaskId()); assertEquals("CONTINUED", child.relationType()); assertEquals(initial.taskId(), child.parentTaskId());
        assertEquals("PENDING", child.state()); assertEquals(1, child.revision());
        String assetId = fixtureAsset("result"); String fileId = UUID.randomUUID().toString();
        var file = new TaskCenterRows.FileRow(); file.id=fileId; file.resultSetId=returned.resultId(); file.sheetId="BUNDLE"; file.copyIndex=1;
        file.role="REPORT"; file.assetId=Long.parseLong(assetId); file.fileName="history.txt"; file.contentType="text/plain"; file.sha256=hashText(""); file.fileSize=0; file.seq=1;
        tx.execute(status -> { mapper.insertFile(file); return null; });
        var childAssignment = claim(); var payload = (TaskCenterModels.TaskPayload)childAssignment.payload();
        assertEquals(initial.taskId(), payload.historyRef().parentTaskId()); assertEquals(initial.taskId(), payload.continuationContext().getJSONObject("context").getString("sourceTaskId"));
        var ancestor = history.rounds(initial.taskId(), 1, 20, "prd101-mac-test", childAssignment.assignmentId()); assertEquals(1, ancestor.total());
        assertEquals(fileId, history.file(initial.taskId(), fileId, "prd101-mac-test", childAssignment.assignmentId()).id);
        assertThrows(ServiceException.class, () -> history.file(child.taskId(), fileId, "prd101-mac-test", childAssignment.assignmentId()));
        assertThrows(ServiceException.class, () -> history.rounds(initial.taskId(), 1, 20, "wrong", childAssignment.assignmentId()));
        owner(); var unrelated = tasks.submit(new TaskCenterModels.Submit("task-center/v1", prefix+":unrelated", "WEB_FUNCTION", null, spec("无关任务")));
        mac(); assertThrows(ServiceException.class, () -> history.rounds(unrelated.taskId(), 1, 20, "prd101-mac-test", childAssignment.assignmentId()));
        assertThrows(ServiceException.class, () -> history.rounds(initial.taskId(), 1, 20, null, null));
        login(9999, "other-owner"); assertThrows(ServiceException.class, () -> history.rounds(initial.taskId(), 1, 20, null, null));
        owner(); var stopped = tx.execute(status -> tasks.terminate(unrelated.taskId(), new TaskCenterModels.Terminate(prefix+":stop", unrelated.rowVersion(), "终止后续作测试")));
        var fromTerminated = tx.execute(status -> continuations.continueTask(unrelated.taskId(), new TaskCenterModels.Continue(prefix+":terminated-child", stopped.rowVersion(), "从终止记录继续", null)));
        assertEquals("TERMINATED", tasks.get(unrelated.taskId()).state()); assertEquals("CONTINUED", tasks.get(fromTerminated.newTaskId()).relationType());
        stop(child.taskId()); stop(fromTerminated.newTaskId());
    }
    @Test void nineBusinessCategoriesRemainTypedAndDispatchUsesOnlyDeclaredRealCapabilities() {
        owner(); String reference = fixtureAsset("nine-types"); var ids = new java.util.ArrayList<String>(); String genericTask = null;
        for (String type : List.of("PRACTICE", "VARIANT", "INTAKE", "ERROR_COLLECTION", "GRADING", "COURSEWARE", "KNOWLEDGE", "LESSON_PLAN", "ADHOC")) {
            var raw = spec("按实际业务分类保存").raw(); raw.put("taskType", type);
            raw.put("attachments", List.of(JSONObject.of("assetId", reference, "order", 1)));
            raw.put("parameters", JSONObject.of("exerciseCount", 1, "questionsPerExercise", 1, "originalCount", 1, "variantCount", 2, "extensionCount", 1));
            var receipt = tasks.submit(new TaskCenterModels.Submit("task-center/v1", prefix+":"+type, "WEB_FUNCTION", null, TaskCenterModels.Spec.fromJson(raw)));
            ids.add(receipt.taskId()); var persisted = tasks.get(receipt.taskId()); assertEquals(type, persisted.taskType()); assertNull(persisted.skillRef());
            if ("ADHOC".equals(type)) { genericTask = receipt.taskId(); }
        }
        for (int size : List.of(5, 20)) {
            queryCounter.statements.clear(); var page = tasks.list(1, size, null, null, null, prefix);
            assertEquals(9, page.total()); assertEquals(Math.min(9, size), page.rows().size());
            assertEquals(List.of("countWorks", "works", "queuedContinuations"), queryCounter.statements);
        }
        queryCounter.statements.clear(); var empty = tasks.list(3, 20, null, null, null, prefix);
        assertEquals(9, empty.total()); assertTrue(empty.rows().isEmpty()); assertEquals(List.of("countWorks", "works"), queryCounter.statements);
        var assignment = claim(); assertEquals(genericTask, ((TaskCenterModels.TaskPayload)assignment.payload()).taskId());
        stop(genericTask); assertNull(claim()); owner(); for (String task : ids) { if (!task.equals(genericTask)) { stop(task); } }
    }
    @org.apache.ibatis.plugin.Intercepts(@org.apache.ibatis.plugin.Signature(type=org.apache.ibatis.executor.Executor.class, method="query",
            args={org.apache.ibatis.mapping.MappedStatement.class, Object.class, org.apache.ibatis.session.RowBounds.class, org.apache.ibatis.session.ResultHandler.class}))
    static class QueryCounter implements org.apache.ibatis.plugin.Interceptor {
        final java.util.List<String> statements = new java.util.ArrayList<>();
        @Override public Object intercept(org.apache.ibatis.plugin.Invocation invocation) throws Throwable {
            String statement = ((org.apache.ibatis.mapping.MappedStatement)invocation.getArgs()[0]).getId();
            synchronized (statements) { statements.add(statement.substring(statement.lastIndexOf('.')+1)); }
            return invocation.proceed();
        }
    }
    @Test void inputFilesAreOneBoundedBatchAndDownloadRequiresCurrentWorkerFrozenReference() {
        owner(); String first=fixtureAsset("input-one"),second=fixtureAsset("input-two"),unrelated=fixtureAsset("input-unrelated");
        var raw=spec("读取冻结参考").raw(); raw.put("attachments", List.of(JSONObject.of("assetId",second,"order",1,"selectionNote","先读第二份"),JSONObject.of("assetId",first,"order",2)));
        var submitted=tasks.submit(new TaskCenterModels.Submit("task-center/v1",prefix+":inputs","WEB_FUNCTION",null,TaskCenterModels.Spec.fromJson(raw)));
        var assignment=claim(); var payload=(TaskCenterModels.TaskPayload)assignment.payload();
        assertEquals(List.of(second,first),payload.inputFiles().stream().map(TaskCenterModels.InputFile::assetId).toList());
        assertEquals("先读第二份",payload.inputFiles().get(0).selectionNote()); assertEquals(hash(payload.inputEnvelope()),payload.inputHash());
        var work=mapper.work(submitted.taskId()); var submission=mapper.submission(submitted.submissionId()); queryCounter.statements.clear();
        assertEquals(payload.inputFiles(),inputs.files(work,submission)); assertEquals(List.of("assets"),queryCounter.statements);
        var file=inputs.file(assignment.assignmentId(),first,"prd101-mac-test"); assertEquals(first,file.assetId());
        assertEquals("fixture.pdf",file.name()); assertEquals("application/pdf",file.contentType()); assertEquals(0,file.size()); assertEquals(hashText(""),file.sha256());
        assertThrows(ServiceException.class,()->inputs.file(assignment.assignmentId(),unrelated,"prd101-mac-test"));
        assertThrows(ServiceException.class,()->inputs.file(assignment.assignmentId(),first,"other-executor"));
        assertThrows(ServiceException.class,()->inputs.file("missing-execution",first,"prd101-mac-test"));
        owner(); assertThrows(ServiceException.class,()->inputs.file(assignment.assignmentId(),first,"prd101-mac-test")); mac();
        tx.execute(status->{ var execution=mapper.execution(assignment.assignmentId()); execution.leaseUntil=1; mapper.updateExecution(execution);
            assertEquals(410,assertThrows(ServiceException.class,()->inputs.file(execution.id,first,"prd101-mac-test")).getCode()); status.setRollbackOnly(); return null; });
        assertNotNull(inputs.file(assignment.assignmentId(),first,"prd101-mac-test")); stop(submitted.taskId()); mac();
        assertEquals(409,assertThrows(ServiceException.class,()->inputs.file(assignment.assignmentId(),first,"prd101-mac-test")).getCode());
    }
    @Test void compactContinuationFromV1KeepsOldRowsAndStaysFlatAcrossRoundsAndTerminalChild() {
        owner(); var source=tx.execute(status->tasks.create(spec("完整历史原要求"),"WEB_FUNCTION",String.valueOf(OWNER_ID),OWNER,prefix+":v1-source",hashText("v1-source"),null));
        var sourceSubmission=mapper.submission(source.currentSubmissionId); stop(source.id);
        var explicit=JSONObject.of("kind","FEEDBACK","text","旧v1显式意见完整保留\n第二行","feedbackId",prefix+":explicit");
        var legacyContext=JSONObject.of("sourceTaskId",source.id,"sourceSubmissionId",sourceSubmission.id,"parentTaskId",null,
                "inputHash",sourceSubmission.inputHash,"specSnapshot",object(sourceSubmission.configJson),"feedbackSnapshot",new JSONArray(),"supplement","旧v1补充","basedOnResult",null);
        var legacy=new JSONArray(); legacy.add(JSONObject.of("kind","CONTINUATION","supplement","旧v1补充","continuationContext",JSONObject.of("context",legacyContext,"contextHash",hash(legacyContext)))); legacy.add(explicit);
        var seeded=tx.execute(status->tasks.create(spec("旧v1轮完整要求"),"WEB_FUNCTION",String.valueOf(OWNER_ID),OWNER,prefix+":v1-seed",hashText("v1-seed"),mapper.work(source.id),legacy,null,"CONTINUED"));
        var legacySubmission=mapper.submission(seeded.currentSubmissionId); String original=legacySubmission.feedbackSnapshotJson; String originalHash=legacySubmission.inputHash;
        for (int i=1;i<=12;i++) {
            var current=tasks.get(seeded.id); String sourceId=current.currentSubmissionId(); String sourceHash=mapper.submission(sourceId).inputHash;
            String operation=prefix+":compact-round:"+i;
            var receipt=tx.execute(status->continuations.continueTask(seeded.id,new TaskCenterModels.Continue(operation,current.rowVersion(),"第"+operation.substring(operation.lastIndexOf(':')+1)+"轮补充",null)));
            var row=mapper.submission(receipt.submissionId()); var snapshot=array(row.feedbackSnapshotJson).getJSONObject(0).getJSONObject("continuationContext"); var context=snapshot.getJSONObject("context");
            assertEquals("task-continuation/v2",snapshot.getString("schemaVersion")); assertEquals(sourceId,context.getString("sourceSubmissionId")); assertEquals(sourceHash,context.getString("inputHash"));
            assertEquals(hash(context),snapshot.getString("contextHash")); assertTrue(context.getJSONArray("feedbackSnapshot").stream().noneMatch(value->"CONTINUATION".equals(((JSONObject)value).getString("kind"))));
            if (i==1) { assertEquals(new JSONArray(List.of(explicit)),context.getJSONArray("feedbackSnapshot")); }
            assertTrue(row.feedbackSnapshotJson.length()<5000,"New stored feedback must remain flat across real SQL rounds");
        }
        assertEquals(original,mapper.submission(legacySubmission.id).feedbackSnapshotJson); assertEquals(originalHash,mapper.submission(legacySubmission.id).inputHash);
        var assigned=claim(); var request=result(assigned); var returned=tx.execute(status->worker.result(assigned.assignmentId(),request)); owner(); var view=tasks.get(seeded.id);
        var confirmed=tx.execute(status->tasks.confirm(seeded.id,new TaskCenterModels.Confirm(prefix+":compact-confirm",view.rowVersion(),returned.resultId(),returned.resultVersion(),request.manifestHash())));
        var childReceipt=tx.execute(status->continuations.continueTask(seeded.id,new TaskCenterModels.Continue(prefix+":compact-child",confirmed.rowVersion(),"已完成后沿历史继续",null)));
        assertEquals("COMPLETED",tasks.get(seeded.id).state()); var child=tasks.get(childReceipt.newTaskId()); assertEquals("CONTINUED",child.relationType());
        var childSubmission=mapper.submission(child.currentSubmissionId()); var frozen=array(childSubmission.feedbackSnapshotJson).getJSONObject(0).getJSONObject("continuationContext"); var context=frozen.getJSONObject("context");
        assertEquals("task-continuation/v2",frozen.getString("schemaVersion")); assertEquals(returned.resultId(),context.getJSONObject("basedOnResult").getString("resultId"));
        assertFalse(context.getJSONObject("basedOnResult").containsKey("manifest")); assertEquals(13,history.rounds(seeded.id,1,20,null,null).total());
        var childAssignment=claim(); var historical=history.rounds(seeded.id,1,20,"prd101-mac-test",childAssignment.assignmentId());
        var old=historical.rows().stream().filter(row->row.submissionId().equals(legacySubmission.id)).findFirst().orElseThrow();
        assertEquals(originalHash,old.inputHash()); assertEquals(hash(old.inputEnvelope()),old.inputHash()); assertEquals(array(original),old.inputEnvelope().getJSONArray("feedbackSnapshot"));
        stop(child.taskId()); stop(seeded.id);
    }
    String fixtureAsset(String suffix) {
        String external = prefix+":"+suffix;
        jdbc.update("INSERT INTO kb_asset(purpose,storage_provider,bucket_name,object_key,original_name,content_type,file_size,sha256,status,test_run_id,external_key,create_by) VALUES('SOURCE_ORIGINAL','LOCAL_FS','local',?,'fixture.pdf','application/pdf',0,?,'READY',?,?,?)",
                "knowledge-library/e2e/"+external, hashText(""), prefix, external, OWNER);
        return String.valueOf(jdbc.queryForObject("SELECT asset_id FROM kb_asset WHERE create_by=? AND external_key=?", Long.class, OWNER, external));
    }
    void stop(String id) { owner(); var current = tasks.get(id); tx.execute(status -> tasks.terminate(id, new TaskCenterModels.Terminate(prefix+":cleanup:"+id, current.rowVersion(), "本轮隔离SQL回归结束"))); }
    static void owner() { login(OWNER_ID, OWNER); } static void mac() { login(2, "prd101-worker"); }
    static void login(long id, String name) { var user = new SysUser(id); user.setUserName(name); var principal = new LoginUser(id, 1L, user, Set.of("*:*:*")); SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(principal, null, List.of())); }
}
