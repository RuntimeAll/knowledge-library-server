package com.ruoyi.knowledge.pipeline;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.core.domain.entity.SysUser;
import com.ruoyi.common.core.domain.model.LoginUser;
import com.ruoyi.knowledge.importing.mapper.KbImportMapper;
import com.ruoyi.knowledge.review.KbCandidateProxy;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

class KbPipelineServiceTest {
    @TempDir Path directory;
    KbPipelineStore store;
    KbPipelineService service;
    KbCandidateProxy proxy;
    KbImportMapper imports;
    @BeforeEach void setup() throws Exception {
        imports=mock(KbImportMapper.class); when(imports.selectInstanceId()).thenReturn("instance-example");
        store=new KbPipelineStore(directory.toString());
        proxy=new KbCandidateProxy("http://127.0.0.1:1", "", imports, "writer", "77", "teacher-example");
        var field=KbCandidateProxy.class.getDeclaredField("pipelineStore"); field.setAccessible(true); field.set(proxy,store);
        service=new KbPipelineService(store, imports, proxy, "writer", "77", "teacher-example", 60);
        login(42L,"teacher-example");
    }
    @AfterEach void close() { store.close(); SecurityContextHolder.clearContext(); }
    PipelineModels.Submission submission(String key) {
        String raw="{\"schemaVersion\":\"pipeline-input/v1\",\"groups\":[{\"groupKey\":\"g1\",\"record\":{\"metadata\":{\"subject\":\"MATH\"},\"stem\":\"1+1=?\"}}]}";
        return new PipelineModels.Submission(key,"textbook-v1",raw,KbPipelineStore.hash(raw));
    }
    PipelineModels.Assignment claim() { login(77L,"writer"); return service.claim(new PipelineModels.Claim("mac-a")); }
    @Test void submissionIsIdempotentOwnedAndPagedWithoutWorkerAuthority() {
        var first=service.submit(submission("first")); assertEquals(first,service.submit(submission("first")));
        service.submit(submission("second")); assertEquals(2,service.list(1,1).total()); assertEquals(1,service.list(2,1).rows().size());
        var original=submission("first");
        assertThrows(ServiceException.class,()->service.submit(new PipelineModels.Submission("first","different",original.inputJson(),original.inputSha256())));
        login(43L,"another"); assertEquals(0,service.list(1,20).total()); assertThrows(ServiceException.class,()->service.get(first.runId()));
        assertThrows(ServiceException.class,()->service.claim(new PipelineModels.Claim("mac-a")));
        login(77L,"writer"); assertThrows(ServiceException.class,()->service.submit(submission("worker-submit")));
    }
    @Test void pauseContinueCancelFenceStaleResultsAndDoNotAllowAnotherWorkerToSteal() {
        var view=service.submit(submission("lease")); var assignment=claim();
        assertNull(service.claim(new PipelineModels.Claim("mac-b")));
        login(42L,"teacher-example");
        var command=new PipelineModels.Control("pause",view.version(),"PAUSE");
        var paused=service.control(view.runId(),command); assertEquals(paused,service.control(view.runId(),command));
        login(77L,"writer"); assertEquals("PAUSED",service.heartbeat(view.runId(),assignment.lease()).state());
        assertThrows(ServiceException.class,()->service.progress(view.runId(),progress(assignment,"ACTIVE")));
        login(42L,"teacher-example"); var resumed=service.control(view.runId(),new PipelineModels.Control("resume",paused.version(),"CONTINUE"));
        login(77L,"writer"); assertThrows(ServiceException.class,()->service.progress(view.runId(),progress(assignment,"ACTIVE")));
        var again=claim(); assertEquals(view.runId(),again.task().runId()); assertEquals(resumed.epoch(),again.lease().epoch());
        assertEquals("RUNNING",service.progress(view.runId(),progress(again,"WAITING_APPROVAL")).state());
        login(42L,"teacher-example"); service.control(view.runId(),new PipelineModels.Control("cancel",resumed.version(),"CANCEL"));
        login(77L,"writer"); assertThrows(ServiceException.class,()->service.progress(view.runId(),progress(again,"COMPLETE"))); assertNull(claim());
    }
    @Test void expirationRejectsWritesAndOriginalWorkerRecoversAfterRestart() {
        var view=service.submit(submission("restart")); var first=claim();
        var job=store.get(view.runId()); job.leaseUntil=1; store.save(job);
        assertThrows(ServiceException.class,()->service.progress(view.runId(),progress(first,"ACTIVE")));
        store.close(); store=new KbPipelineStore(directory.toString());
        service=new KbPipelineService(store,imports,proxy,"writer","77","teacher-example",60);
        assertNull(service.claim(new PipelineModels.Claim("mac-b"))); var recovered=claim();
        assertEquals(first.lease(),recovered.lease());
        assertEquals("COMPLETE",service.progress(view.runId(),progress(recovered,"COMPLETE")).state());
    }
    @Test void waitingTaskDoesNotStarveNewQueuedWork() {
        service.submit(submission("waiting")); var waiting = claim();
        service.progress(waiting.task().runId(), progress(waiting, "WAITING_APPROVAL"));
        login(42L,"teacher-example"); var next = service.submit(submission("new-work"));
        assertEquals(next.runId(), claim().task().runId());
        assertFalse(waiting.lease().toString().contains(waiting.lease().leaseToken()));
    }
    @Test void uploadedCandidateIsReadableWithoutMacAndInvalidatesAtControlFence() throws Exception {
        var view=service.submit(submission("candidate")); var assignment=claim();
        JSONObject value=JSON.parseObject(getClass().getResourceAsStream("/review/pipeline-candidate-hash-vector.json").readAllBytes());
        value.put("runId",view.runId()); value.put("workerKind","CODEX"); value.put("current",true);
        JSONObject canonical=JSON.parseObject(value.getString("canonicalCandidateJson")); canonical.put("runId",view.runId());
        // Python retains null source-locator fields; Java serializers commonly omit them.
        JSONObject locator=JSON.parseObject("{\"physicalPage\":null,\"printedPage\":null,\"questionNo\":null,\"note\":null}");
        canonical.put("sourceLocator",locator); value.put("sourceLocator",locator);
        value.put("canonicalCandidateJson",canonical.toJSONString()); value.put("candidateHash",KbPipelineStore.hash(canonical.toJSONString()));
        var candidate=tools.jackson.databind.json.JsonMapper.builder().build().readValue(JSON.toJSONBytes(value),KbCandidateProxy.Candidate.class);
        service.upload(view.runId(),new PipelineModels.CandidateUpload(assignment.lease(),candidate));
        service.upload(view.runId(),new PipelineModels.CandidateUpload(assignment.lease(),candidate));
        login(42L,"teacher-example"); assertTrue(proxy.get(view.runId(),candidate.candidateKey()).current());
        service.control(view.runId(),new PipelineModels.Control("pause",view.version(),"PAUSE"));
        assertFalse(proxy.get(view.runId(),candidate.candidateKey()).current());
        login(43L,"other"); assertThrows(ServiceException.class,()->proxy.get(view.runId(),candidate.candidateKey()));
    }
    @Test void missingAndCompetingStorageFailClosed() {
        service.submit(submission("storage"));
        try(var competing=new KbPipelineStore(directory.toString())) { assertThrows(ServiceException.class,()->competing.ids("teacher-example")); }
        try(var missing=new KbPipelineStore(directory.resolve("missing").toString())) { assertThrows(ServiceException.class,()->missing.ids("teacher-example")); }
    }
    PipelineModels.Progress progress(PipelineModels.Assignment a,String state) {
        String json=JSONObject.of("runId",a.task().runId(),"ownerUsername","teacher-example","instanceId","instance-example","status",state).toJSONString();
        return new PipelineModels.Progress(a.lease(),json,KbPipelineStore.hash(json));
    }
    static void login(Long id,String name) {
        SysUser user=new SysUser(); user.setUserId(id); user.setUserName(name);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(new LoginUser(id,null,user,Set.of()),null,List.of()));
    }
}
