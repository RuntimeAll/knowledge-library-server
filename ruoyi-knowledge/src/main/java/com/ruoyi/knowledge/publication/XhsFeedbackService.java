package com.ruoyi.knowledge.publication;

import static com.ruoyi.knowledge.publication.PublicationSupport.*;
import static com.ruoyi.knowledge.publication.XhsObservation.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.ruoyi.common.utils.SecurityUtils;
import java.util.*;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** A scoped adapter for the existing, seller-verified training-camp ledger. */
@Service
public class XhsFeedbackService {
    private final PublicationService publications;
    private final PublicationSupport support;
    private final XhsLedger ledger;

    public XhsFeedbackService(PublicationService publications, DataSource source) {
        this.publications = publications;
        this.support = publications.support;
        this.ledger = new XhsLedger(new JdbcTemplate(source), support);
    }

    private void authorize(String action) {
        support.permission(action);
        // The existing ledger links teachers to platform accounts, not to arbitrary system users.
        // Only the established materials identity can operate this one teacher's channel.
        if (!"yumi-materials".equals(support.actor()) || !Long.valueOf(132).equals(SecurityUtils.getUserId())) {
            throw fail(403, "FORBIDDEN", "此身份未获训练营经营数据权限");
        }
    }

    public Map<String,Object> write(Long id, JsonNode command) {
        authorize("edit");
        support.permission("query");
        support.requireDistribution();
        XhsObservation sample = new XhsObservation(id, command);
        return support.transaction(() -> {
            var row = publications.lock(id);
            support.own(row);
            String account = ledger.owner(true);
            JsonNode previous = ledger.find(account,id,sample.key);
            if (previous!=null) {
                same(previous.equals(command));
                return result(id,account,sample,"UNCHANGED");
            }
            if (!"ON_SALE".equals(row.status) || !"READY".equals(row.shareState) || row.deletedAt!=null
                    || !Objects.equals(row.contentVersion,sample.version)
                    || !Objects.equals(row.sharedContentVersion,row.contentVersion)
                    || row.lastSaleOperationId==null
                    || !publications.mapper.publicSaleExists(id,row.lastSaleOperationId,row.contentVersion)) {
                throw fail(409,"VERSION_CONFLICT","须核实原发布稿、版本和已完成的发售记录");
            }
            ledger.save(account,id,sample);
            same(command.equals(ledger.find(account,id,sample.key)));
            return result(id,account,sample,"RECORDED");
        });
    }

    public Map<String,Object> read(Long id, String batchKey) {
        authorize("query");
        check(batchKey!=null && HEX.matcher(batchKey).matches());
        support.own(publications.require(id));
        String account=ledger.owner(false);
        JsonNode payload=ledger.find(account,id,batchKey);
        if (payload==null) throw fail(404,"NOT_FOUND","本资料未找到对应的渠道观测");
        XhsObservation sample=new XhsObservation(id,payload);
        same(sample.key.equals(batchKey));
        return result(id,account,sample,"VERIFIED");
    }

    private Map<String,Object> result(long id,String account,XhsObservation sample,String status) {
        int count=ledger.verify(account,id,sample);
        return Map.of("status",status,"publicationId",Long.toString(id),"contentVersion",sample.version,
            "batchKey",sample.key,"metricCount",count,"observation",support.decode(support.encode(sample.payload),Map.class));
    }

    static void same(boolean condition) {
        if (!condition) throw fail(409,"OBSERVATION_CONFLICT","原始批次、关联或同一时点指标不一致，请核对原回执");
    }
}
