package com.ruoyi.knowledge.publication;

import static com.ruoyi.knowledge.publication.PublicationSupport.*;
import static com.ruoyi.knowledge.publication.XhsFeedbackService.same;
import static com.ruoyi.knowledge.publication.XhsObservation.*;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;

/** Appends to PRD-018's existing schema. All lookups are scoped to one verified teacher. */
final class XhsLedger {
    private static final DateTimeFormatter UTC = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneOffset.UTC);
    private static final String CHANNEL="xhs-feedback/v1/";
    private final JdbcTemplate db;
    private final PublicationSupport json;
    XhsLedger(JdbcTemplate db,PublicationSupport json) { this.db=db; this.json=json; }

    String owner(boolean lock) {
        var matches=db.queryForList("SELECT a.account_key FROM kb_xhs_teacher_account t JOIN kb_xhs_account a " +
                "ON a.account_key=t.account_key WHERE t.teacher_key=? AND a.account_key=CONCAT('XHS:',a.platform_account_id)" +
                (lock?" FOR UPDATE":""),String.class,"teacher-wu-001");
        if (matches.size()!=1) throw fail(403,"FORBIDDEN","老师与渠道账号绑定缺失或不唯一");
        return matches.get(0);
    }

    JsonNode find(String account,long id,String key) {
        var rows=db.queryForList("SELECT source_manifest FROM kb_xhs_batch WHERE account_key=? AND batch_key=? AND source_root=?",
                String.class,account,key,CHANNEL+id);
        return rows.isEmpty()?null:json.decode(rows.get(0),JsonNode.class);
    }

    private record Item(String entity,String snapshot,String local,String kind,JsonNode data,Instant time) {
        boolean note() {return kind.equals("NOTE");}
    }
    private List<Item> items(String account,XhsObservation sample) {
        List<Item> result=new ArrayList<>();
        result.add(item(account,sample,"PRODUCT",sample.product,sample.sold));
        for(JsonNode n:sample.notes) result.add(item(account,sample,"NOTE",n,sample.observed));
        return result;
    }
    private Item item(String account,XhsObservation sample,String kind,JsonNode data,Instant time) {
        String local=text(data,"key");
        String entity=json.hash(List.of(account,kind,local));
        return new Item(entity,json.hash(List.of(sample.key,entity)),local,kind,data,time);
    }

    void save(String account,long id,XhsObservation sample) {
        db.update("INSERT INTO kb_xhs_batch(batch_key,account_key,source_root,source_manifest,imported_at) VALUES(?,?,?,?,UTC_TIMESTAMP(6))",
                sample.key,account,CHANNEL+id,json.encode(sample.payload));
        List<Item> list=items(account,sample);
        for(Item row:list) {
            ensureEntity(account,id,row);
            JsonNode n=row.data;
            db.update("INSERT INTO kb_xhs_snapshot(snapshot_key,batch_key,entity_key,captured_at,title,note_url,price_minor,currency,"+
                "source_path,source_sha256,raw_json) VALUES(?,?,?,?,?,?,?,?,?,?,?)",row.snapshot,sample.key,row.entity,UTC.format(row.time),
                text(n,row.note()?"title":"name"),row.note()?text(n,"url"):null,row.note()?null:number(n,"priceFen",false),
                row.note()?null:"CNY",CHANNEL+sample.key,text(sample.payload,"evidenceSha256"),json.encode(n));
            if (row.note()) {
                db.update("INSERT INTO kb_xhs_note_product(note_snapshot_key,product_entity_key) VALUES(?,?)",
                        row.snapshot,list.get(0).entity);
            }
        }
        var all=metrics(account,sample,list);
        var existing=stored(account,all);
        List<Object[]> additions=new ArrayList<>();
        for(var entry:all.entrySet()) {
            String key=entry.getKey(); Metric m=entry.getValue();
            if (existing.containsKey(key)) {
                same(existing.get(key).matches(m));
                continue;
            }
            additions.add(new Object[]{key,account,sample.key,m.entity,m.snapshot,m.code,m.label,
                    m.value==null?null:m.value.toString(),m.value,m.unit,m.scope,m.time,m.availability,
                    m.source,json.encode(List.of(sample.key,text(sample.payload,"evidenceSha256")))});
        }
        if(!additions.isEmpty()) db.batchUpdate("INSERT INTO kb_xhs_metric(metric_key,account_key,batch_key,entity_key,snapshot_key,"+
                "metric_code,raw_label,raw_value,value_integer,unit,scope,captured_at,availability,definition_note,evidence_json) "+
                "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",additions);
    }

    private void ensureEntity(String account,long id,Item r) {
        var found=db.queryForList("SELECT entity_key FROM kb_xhs_entity WHERE account_key=? AND kind=? AND local_key=?",
                String.class,account,r.kind,r.local);
        String binding=json.hash(List.of(CHANNEL,r.entity,id));
        if(found.isEmpty()) {
            db.update("INSERT INTO kb_xhs_entity(entity_key,account_key,kind,local_key,identity_status,created_at) "+
                    "VALUES(?,?,?,?,'PROVISIONAL_LOCAL_KEY',UTC_TIMESTAMP(6))",r.entity,account,r.kind,r.local);
            db.update("INSERT INTO kb_xhs_binding(binding_key,entity_key,publication_id,verified_at,evidence) "+
                    "VALUES(?,?,?,UTC_TIMESTAMP(6),?)",binding,r.entity,id,CHANNEL+id);
        } else {
            same(found.equals(List.of(r.entity)));
            same(db.queryForList("SELECT binding_key FROM kb_xhs_binding WHERE entity_key=? AND publication_id=?",
                    String.class,r.entity,id).contains(binding));
        }
        if(r.note()) {
            var links=db.queryForList("SELECT DISTINCT s.entity_key FROM kb_xhs_snapshot s JOIN kb_xhs_entity e "+
                    "ON e.entity_key=s.entity_key WHERE e.account_key=? AND e.kind='NOTE' AND s.note_url=?",
                    String.class,account,text(r.data,"url"));
            same(links.isEmpty() || links.equals(List.of(r.entity)));
            same(db.queryForList("SELECT snapshot_key FROM kb_xhs_snapshot WHERE entity_key=? AND note_url<>? LIMIT 1",
                    String.class,r.entity,text(r.data,"url")).isEmpty());
        }
    }

    private record Metric(String entity,String snapshot,String code,String label,Long value,String unit,
                          String scope,String time,String availability,String source) {
        // Same observation in a later batch still references its first snapshot.
        boolean matches(Metric other) {
            return Objects.equals(entity,other.entity) && code.equals(other.code) && label.equals(other.label)
                    && Objects.equals(value,other.value) && unit.equals(other.unit) && scope.equals(other.scope)
                    && time.equals(other.time) && availability.equals(other.availability) && source.equals(other.source);
        }
    }

    private Map<String,Metric> metrics(String account,XhsObservation sample,List<Item> items) {
        Map<String,Metric> result=new LinkedHashMap<>();
        add(result,account,null,"accountSold",number(sample.payload,"accountSold",true),sample.sold,"个人售卖");
        add(result,account,null,"followers",number(sample.payload,"followers",true),sample.observed,"本人主页");
        for (Item row:items) {
            for(String field:row.note()?NOTE:PRODUCT)
                add(result,account,row,field,number(row.data,field,true),row.time,text(row.data,"source"));
        }
        return result;
    }
    private void add(Map<String,Metric> target,String account,Item row,String field,Long value,Instant time,String source) {
        String code=switch(field) {
            case "accountSold" -> "account_sold_orders";
            case "orderMatches" -> "order_matches";
            case "attributedPaid" -> "attributed_paid_orders";
            default -> field;
        };
        String label=switch(field) {
            case "accountSold" -> "顺利卖出了";
            case "followers" -> "粉丝";
            case "orderMatches" -> "商品名检索命中";
            case "reads" -> source.contains("创作者中心")?"观看数（实时）":"浏览";
            case "likes" -> "点赞"; case "favorites" -> "收藏"; case "comments" -> "评论";
            case "impressions" -> "曝光数"; case "clicks" -> "商品点击";
            case "attributedPaid" -> "平台归因支付订单";
            case "actual_transaction_sales" -> "已售"; case "paid_orders" -> "支付订单数";
            case "paid_units" -> "支付件数"; case "completed_orders" -> "完成订单数";
            case "refund_orders" -> "退款订单数"; case "refund_units" -> "退款件数";
            case "paid_amount" -> "支付金额（分）"; case "refund_amount" -> "退款金额（分）";
            case "net_received" -> "实收（分）"; default -> throw new IllegalArgumentException();
        };
        String scope=field.equals("followers") || field.equals("orderMatches")?"UNSPECIFIED":"CUMULATIVE";
        String entity=row==null?null:row.entity;
        String key=json.hash(Arrays.asList(CHANNEL,account,entity,code,scope,UTC.format(time)));
        same(target.put(key,new Metric(entity,row==null?null:row.snapshot,code,label,value,
                MONEY.contains(field)?"CNY_CENT":"COUNT",scope,UTC.format(time),value==null?"UNKNOWN":"CAPTURED",source))==null);
    }

    private Map<String,Metric> stored(String account,Map<String,Metric> wanted) {
        String params=String.join(",",Collections.nCopies(wanted.size(),"?"));
        List<String> args=new ArrayList<>(wanted.keySet()); args.add(account);
        Map<String,Metric> result=new HashMap<>();
        db.query("SELECT metric_key,entity_key,snapshot_key,metric_code,raw_label,value_integer,unit,scope,"+
                "DATE_FORMAT(captured_at,'%Y-%m-%d %H:%i:%s'),availability,definition_note FROM kb_xhs_metric "+
                "WHERE metric_key IN ("+params+") AND account_key=?",(RowCallbackHandler)rs -> {
                    Long n=rs.getObject(6)==null?null:rs.getLong(6);
                    result.put(rs.getString(1),new Metric(rs.getString(2),rs.getString(3),rs.getString(4),
                            rs.getString(5),n,rs.getString(7),rs.getString(8),rs.getString(9),rs.getString(10),rs.getString(11)));
                },args.toArray());
        return result;
    }

    int verify(String account,long id,XhsObservation sample) {
        List<Item> items=items(account,sample);
        Map<String,Item> pending=new HashMap<>();
        for(Item r:items) pending.put(r.snapshot,r);
        db.query("SELECT s.snapshot_key,s.entity_key,s.source_sha256,s.raw_json,np.product_entity_key FROM kb_xhs_snapshot s "+
                "JOIN kb_xhs_binding b ON s.entity_key=b.entity_key AND b.publication_id=? "+
                "LEFT JOIN kb_xhs_note_product np ON s.snapshot_key=np.note_snapshot_key WHERE s.batch_key=?",
                (RowCallbackHandler)rs -> {
                    Item item=pending.remove(rs.getString(1));
                    same(item!=null && item.entity.equals(rs.getString(2)) && text(sample.payload,"evidenceSha256").equals(rs.getString(3))
                            && item.data.equals(json.decode(rs.getString(4),JsonNode.class))
                            && Objects.equals(item.note()?items.get(0).entity:null,rs.getString(5)));
                },id,sample.key);
        same(pending.isEmpty());
        var wanted=metrics(account,sample,items);
        var actual=stored(account,wanted);
        same(wanted.size()==actual.size());
        wanted.forEach((key,m)->same(actual.containsKey(key) && actual.get(key).matches(m)));
        return actual.size();
    }
}
