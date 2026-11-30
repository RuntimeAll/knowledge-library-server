package com.ruoyi.knowledge.taskcenter;

import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.productlibrary.ProductLibraryRows;
import com.ruoyi.knowledge.productlibrary.mapper.ProductLibraryMapper;
import com.ruoyi.knowledge.taskcenter.mapper.TaskCenterMapper;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static com.ruoyi.knowledge.taskcenter.TaskCenterJson.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.*;

class TaskCenterManifestTest {
    TaskCenterMapper facts; ProductLibraryMapper groups; TaskCenterValidation validation;
    TaskCenterRows.Work task; TaskCenterRows.Execution execution; ProductLibraryRows.Work group; ProductLibraryRows.Version version;
    ProductLibraryRows.Member main, answer;
    @BeforeEach void fixture() {
        facts = mock(TaskCenterMapper.class); groups = mock(ProductLibraryMapper.class); validation = new TaskCenterValidation(facts, new TaskCenterCatalog(), groups, mock(com.ruoyi.knowledge.mapper.KbLayoutMapper.class));
        task = new TaskCenterRows.Work(); task.ownerUsername = "admin"; task.taskType = "PRACTICE";
        execution = new TaskCenterRows.Execution(); execution.resolutionJson = canonical(resolution());
        var a = asset(1); var b = asset(2); when(facts.assets(anyList())).thenReturn(List.of(a,b));
        var p = new TaskCenterRows.Product(); p.id=11; p.assetId=1; p.createBy="admin";
        var q = new TaskCenterRows.Product(); q.id=12; q.assetId=2; q.createBy="admin"; when(facts.products(anyList())).thenReturn(List.of(p,q));
        group = new ProductLibraryRows.Work(); group.id="group"; group.createBy="admin"; when(groups.work("group")).thenReturn(group);
        version = new ProductLibraryRows.Version(); version.id="version"; version.workId="group"; version.createBy="admin"; when(groups.version("version")).thenReturn(version);
        main = new ProductLibraryRows.Member(); main.id="main"; main.productId=11; main.assetId=1; main.assetStatus="READY"; main.role="MAIN";
        answer = new ProductLibraryRows.Member(); answer.id="answer"; answer.productId=12; answer.assetId=2; answer.assetStatus="READY"; answer.role="ANSWER_INLINE"; answer.answerForId="main";
        when(groups.members(List.of("version"))).thenReturn(List.of(main,answer));
    }
    JSONObject resolution() { return JSONObject.of("requestedRef",null,"resolution","generic","template",null,"probeKeys",new JSONObject(),"reason","未命中模板可继续"); }
    TaskCenterRows.Asset asset(long id) { var a=new TaskCenterRows.Asset();a.assetId=id;a.fileSize=10;a.sha256="a".repeat(64);a.contentType="application/pdf";a.status="READY";a.createBy="admin";return a; }
    JSONObject file(String id,int order,String role,String asset,String product,String answerFor) { return JSONObject.of("fileId",id,"order",order,"name",id+".pdf","role",role,"assetId",asset,"productId",product,"contentType","application/pdf","size",10,"sha256","a".repeat(64),"pageCount",1,"answerForFileId",answerFor); }
    TaskCenterModels.Manifest manifest(Object work,Object version,List<JSONObject> files) { return TaskCenterModels.Manifest.fromJson(JSONObject.of("schemaVersion","task-manifest/v1","files",files,"knowledgeReceipt",JSONObject.of("productWorkId",work,"productVersionId",version,"questionIds",List.of(),"sourceIds",List.of()),"templateResolution",resolution(),"selfCheck",JSONObject.of("status","PASSED","checks",List.of(),"evidenceAssetIds",List.of()))); }
    List<JSONObject> pair() { return List.of(file("student",1,"STUDENT","1","11",null),file("teacher",2,"TEACHER","2","12","student")); }
    void valid(TaskCenterModels.Manifest manifest) { validation.manifest(task,execution,manifest,hash(manifest.raw())); }
    @Test void acceptsRealOwnerGroupVersionAndAnswerRelationship() { valid(manifest("group","version",pair())); }
    @Test void rejectsFakeGroupVersionOwnerAndMember() {
        assertThrows(ServiceException.class,()->valid(manifest("fake","version",pair())));
        assertThrows(ServiceException.class,()->valid(manifest("group","fake",pair())));
        group.createBy="other-owner";assertThrows(ServiceException.class,()->valid(manifest("group","version",pair())));group.createBy="admin";
        version.workId="other-group";assertThrows(ServiceException.class,()->valid(manifest("group","version",pair())));version.workId="group";
        when(groups.members(List.of("version"))).thenReturn(List.of(main));assertThrows(ServiceException.class,()->valid(manifest("group","version",pair())));
    }
    @Test void requiresTeachingFilesToUseRealProductsAndMatchingAnswerMember() {
        assertThrows(ServiceException.class,()->valid(manifest(null,null,pair())));
        assertThrows(ServiceException.class,()->valid(manifest("group","version",List.of(file("student",1,"STUDENT","1",null,null)))));
        answer.answerForId="unrelated-main";assertThrows(ServiceException.class,()->valid(manifest("group","version",pair())));
        answer.answerForId="main";answer.role="MAIN";assertThrows(ServiceException.class,()->valid(manifest("group","version",pair())));
    }
    @Test void adhocMayReturnUnarchivedReportButMayNotLieAboutDeclaredGroup() {
        task.taskType="ADHOC";var report=List.of(file("report",1,"REPORT","1",null,null));valid(manifest(null,null,report));
        assertThrows(ServiceException.class,()->valid(manifest("fake","fake",report)));
    }
    @Test void frozenGradingRequiresPrivateUploadsFromTheExactExecutionAndNoSharedRefs() {
        task.taskType = "GRADING";
        execution.id = "execution-one";
        execution.resolvedInputSnapshotJson = canonical(JSONObject.of("inputEnvelope", JSONObject.of(
                "spec", JSONObject.of("productionCapabilityRef", JSONObject.of("mappingId", "grading")))));
        var asset = asset(1);
        asset.purpose = com.ruoyi.knowledge.storage.TaskPrivateAssetPurpose.RESULT;
        asset.externalKey = TaskCenterGradingAssets.externalKey(execution.id, "file-report");
        when(facts.assets(anyList())).thenReturn(List.of(asset));
        var files = List.of(file("report", 1, "REPORT", "1", null, null));
        valid(manifest(null, null, files));
        assertEquals(422, assertThrows(ServiceException.class, () -> valid(manifest("group", "version", files))).getCode());
        var withSource = manifest(null, null, files).raw();
        withSource.getJSONObject("knowledgeReceipt").put("sourceIds", List.of("1"));
        assertEquals(422, assertThrows(ServiceException.class,
                () -> valid(TaskCenterModels.Manifest.fromJson(withSource))).getCode());
        assertEquals(422, assertThrows(ServiceException.class, () -> valid(manifest(null, null,
                List.of(file("report", 1, "REPORT", "1", "11", null))))).getCode());
        asset.externalKey = TaskCenterGradingAssets.externalKey("earlier-execution", "file-report");
        assertEquals(422, assertThrows(ServiceException.class, () -> valid(manifest(null, null, files))).getCode());
        asset.externalKey = TaskCenterGradingAssets.externalKey(execution.id, "file-report");
        asset.purpose = "PRODUCT_ORIGINAL";
        assertEquals(422, assertThrows(ServiceException.class, () -> valid(manifest(null, null, files))).getCode());
        // No frozen capability: retain compatibility with the existing grading protocol.
        execution.resolvedInputSnapshotJson = canonical(JSONObject.of("inputEnvelope", JSONObject.of("spec", new JSONObject())));
        valid(manifest(null, null, files));
    }

}
