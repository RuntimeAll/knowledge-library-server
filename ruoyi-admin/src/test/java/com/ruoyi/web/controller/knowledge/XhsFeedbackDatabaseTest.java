package com.ruoyi.web.controller.knowledge;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.ruoyi.common.core.domain.entity.SysUser;
import com.ruoyi.common.core.domain.model.LoginUser;
import com.ruoyi.knowledge.mapper.PublicationMapper;
import com.ruoyi.knowledge.publication.*;
import com.ruoyi.knowledge.review.KbReviewGate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.time.OffsetDateTime;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

class XhsFeedbackDatabaseTest {
    private static ObjectNode input(String when) {
        var root=new ObjectMapper().createObjectNode();
        root.put("contentVersion",1).put("capturedAt",when).put("salesAsOf","2026-01-01T08:00:00+08:00")
            .put("slot","AM").put("batchKey",PublicationSupport.digest("xhs-feedback/v1|71|1|"+OffsetDateTime.parse(when).toInstant()))
            .put("accountSold",9).put("followers",2).put("evidenceSha256","a".repeat(64));
        var p=root.putObject("product").put("key","sale-71-v1").put("source","卖家订单").put("name","测试用虚拟资料").put("priceFen",320);
        p.put("orderMatches",0).put("paid_amount",320);
        for(String k:List.of("actual_transaction_sales","paid_orders","paid_units","completed_orders",
                "refund_orders","refund_units","refund_amount","net_received")) p.putNull(k);
        var a=root.putArray("notes");
        for (int i=0;i<2;i++) {
            var n=a.addObject().put("key","test-"+i).put("title","测试标题").put("topic","几何"+i)
                .put("source","本人主页").put("publishedAt","2026-01-01T07:00:00+08:00").put("url","https://xhslink.com/o/test"+i);
            n.put("reads",20).put("likes",1).put("comments",0);
            for(String k:List.of("impressions","favorites","clicks","attributedPaid")) n.putNull(k);
        }
        return root;
    }

    private static void login(String name) {
        var user=new SysUser();user.setUserId(132L);user.setUserName(name);
        var login=new LoginUser(132L,null,user,Set.of("knowledge:publication:edit","knowledge:publication:query"));
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(login,null,List.of()));
    }
    @AfterEach void clear(){ SecurityContextHolder.clearContext(); }
    private static XhsFeedbackService service(DriverManagerDataSource ds, PublicationMapper mapper) {
        PublicationProperties config=new PublicationProperties();config.setEnabled(true);
        var support=new PublicationSupport(new DataSourceTransactionManager(ds),new KbReviewGate(),config);
        return new XhsFeedbackService(new PublicationService(mapper,support,null,null),ds);
    }

    @Test void rejectsUnknownOrSensitiveFieldsAndUnrelatedActorsBeforeDb() {
        var service=service(new DriverManagerDataSource(),mock(PublicationMapper.class));
        ObjectNode payload=input("2026-01-01T08:01:00+08:00");
        login("admin-test-2");
        assertEquals(403,assertThrows(PublicationException.class,()->service.write(71L,payload)).getCode());
        login("yumi-materials");
        for(var item:List.of(payload.deepCopy().put("buyer","x"),payload.deepCopy().put("slot","PM"),
                input("2026-01-01T14:00:00+08:00").put("slot","PM"),payload.deepCopy().put("accountSold",-2),payload.deepCopy().put("batchKey","a".repeat(64)))) {
            assertEquals(400,assertThrows(PublicationException.class,()->service.write(71L,item)).getCode());
        }
        for(String value:List.of("ＰＡＳＳＷＯＲＤ","订单编号","收货地址","验证码")) {
            var sensitive=payload.deepCopy();
            ((ObjectNode)sensitive.get("product")).put("source",value);
            assertEquals(400,assertThrows(PublicationException.class,()->service.write(71L,sensitive)).getCode());
        }
        ((ObjectNode)payload.get("notes").get(0)).put("key","test-12345678901");
        assertEquals(400,assertThrows(PublicationException.class,()->service.write(71L,payload)).getCode());
        ((ObjectNode)payload.get("notes").get(0)).put("key","test-0");
        ((ObjectNode)payload.get("product")).put("name","https://pan.baidu.com/test");
        assertEquals(400,assertThrows(PublicationException.class,()->service.write(71L,payload)).getCode());
    }

    @Test @EnabledIfEnvironmentVariable(named="KB_XHS_DISPOSABLE_PASSWORD",matches=".+")
    void fullRoundTripOnDisposableLocalSchema() {
        var ds=new DriverManagerDataSource("jdbc:mysql://127.0.0.1:23308/kb_development?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC",
                "kb_developer",System.getenv("KB_XHS_DISPOSABLE_PASSWORD"));
        var db=new JdbcTemplate(ds);
        assertEquals(System.getenv("KB_XHS_TEST_MARKER"),db.queryForObject("SELECT run_id FROM test_xhs_run",String.class));
        var mapper=mock(PublicationMapper.class);
        var row=new PublicationRows.Publication();
        row.id=71L;row.contentVersion=1L;row.sharedContentVersion=1L;row.createBy="yumi-materials";
        row.status="ON_SALE";row.shareState="READY";row.lastSaleOperationId=99L;
        when(mapper.lock(71L)).thenReturn(row);when(mapper.get(71L)).thenReturn(row);
        when(mapper.publicSaleExists(71L,99L,1L)).thenReturn(true);
        var service=service(ds,mapper);
        login("yumi-materials");
        var first=input("2026-01-01T08:01:00+08:00");
        String key=first.get("batchKey").textValue();
        assertEquals(403,assertThrows(PublicationException.class,()->service.write(71L,first)).getCode());
        db.update("INSERT INTO kb_xhs_teacher_account VALUES('XHS:test','teacher-wu-001',UTC_TIMESTAMP(6),'test')");
        row.contentVersion=2L;
        assertEquals(409,assertThrows(PublicationException.class,()->service.write(71L,first)).getCode());
        row.contentVersion=1L;
        assertEquals("RECORDED",service.write(71L,first).get("status"));
        assertEquals("UNCHANGED",service.write(71L,first).get("status"));
        assertEquals("VERIFIED",service.read(71L,key).get("status"));
        assertEquals(409,assertThrows(PublicationException.class,()->service.write(71L,first.deepCopy().put("followers",8))).getCode());
        var second=input("2026-01-01T08:02:00+08:00");
        ((ObjectNode)second.get("product")).put("paid_amount",330);
        assertEquals(409,assertThrows(PublicationException.class,()->service.write(71L,second)).getCode());
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM kb_xhs_batch",Integer.class));
        ((ObjectNode)second.get("product")).put("paid_amount",320);
        ((ObjectNode)second.get("product")).put("source","订单搜索页");
        assertEquals(409,assertThrows(PublicationException.class,()->service.write(71L,second)).getCode());
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM kb_xhs_batch",Integer.class));
        ((ObjectNode)second.get("product")).put("source","卖家订单");
        assertEquals("RECORDED",service.write(71L,second).get("status"));
        assertEquals(4,db.queryForObject("SELECT COUNT(*) FROM kb_xhs_note_product",Integer.class));
        assertEquals(3,db.queryForObject("SELECT COUNT(*) FROM kb_xhs_binding",Integer.class));
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM kb_xhs_metric WHERE metric_code='order_matches' AND value_integer=0",Integer.class));
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM kb_xhs_metric WHERE metric_code='paid_orders' AND availability='UNKNOWN' AND value_integer IS NULL",Integer.class));
        assertEquals(320L,db.queryForObject("SELECT value_integer FROM kb_xhs_metric WHERE metric_code='paid_amount' AND unit='CNY_CENT'",Long.class));
        db.update("UPDATE kb_xhs_metric SET value_integer=321 WHERE metric_code='paid_amount'");
        assertEquals(409,assertThrows(PublicationException.class,()->service.read(71L,key)).getCode());
    }
}
