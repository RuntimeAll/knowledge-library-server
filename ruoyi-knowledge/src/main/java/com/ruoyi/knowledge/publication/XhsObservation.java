package com.ruoyi.knowledge.publication;

import com.fasterxml.jackson.databind.JsonNode;
import static com.ruoyi.knowledge.publication.PublicationSupport.*;
import java.text.Normalizer;
import java.time.*;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.regex.Pattern;

/** The mobile operator submits a bounded aggregate, never an order, buyer, or delivery record. */
final class XhsObservation {
    static final List<String> NOTE = List.of("reads","impressions","likes","favorites","comments","clicks","attributedPaid");
    static final List<String> PRODUCT = List.of("orderMatches","actual_transaction_sales","paid_orders","paid_units",
        "completed_orders","refund_orders","refund_units","paid_amount","refund_amount","net_received");
    static final Set<String> MONEY = Set.of("paid_amount","refund_amount","net_received");
    static final ZoneOffset CN = ZoneOffset.ofHours(8);
    static final Pattern HEX = Pattern.compile("[a-f0-9]{64}");
    static final Pattern SENSITIVE = Pattern.compile(
        "(?i)\\p{Cc}|\\p{Cf}|https?[:：]|www\\.|pan\\.baidu|提取码|口令|买家|订单号|订单编号|收货地址|交易号|手机号|微信|\\d{10,}|密码|验证码|密钥|password|://|token|cookie|@");
    private static final Pattern LINK = Pattern.compile(
        "https://(?:xhslink\\.com/(?:o/|a/)?[a-zA-Z0-9]{2,80}|www\\.xiaohongshu\\.com/(?:explore|discovery/item)/[a-zA-Z0-9]{2,80})");
    private static final Pattern LOCAL = Pattern.compile("[a-zA-Z0-9][a-zA-Z0-9._-]{0,95}");
    final long version;
    final String key;
    final Instant observed, sold;
    final JsonNode product, notes, payload;

    XhsObservation(long publicationId, JsonNode input) {
        exact(input, "batchKey contentVersion capturedAt salesAsOf slot evidenceSha256 accountSold followers product notes", List.of());
        payload = input;
        version = number(input,"contentVersion",false);
        check(version>0);
        observed = instant(input, "capturedAt");
        sold = instant(input, "salesAsOf");
        check(!sold.isAfter(observed) && !observed.isAfter(Instant.now().plusSeconds(300)));
        check(sold.atOffset(CN).toLocalDate().equals(observed.atOffset(CN).toLocalDate()));
        check((observed.atOffset(CN).getHour()<12 ? "AM":"PM").equals(text(input,"slot")));
        check((sold.atOffset(CN).getHour()<12) == (observed.atOffset(CN).getHour()<12));
        key = text(input,"batchKey");
        check(key.equals(digest("xhs-feedback/v1|" + publicationId + "|" + version + "|" + observed)));
        check(HEX.matcher(text(input,"evidenceSha256")).matches());
        number(input,"accountSold",true);
        number(input,"followers",true);
        product = input.get("product");
        exact(product,"key name priceFen source",PRODUCT);
        check(text(product,"key").equals("sale-"+publicationId+"-v"+version));
        check(number(product,"priceFen",false)>0);
        safe(product,"name"); safe(product,"source");
        notes = input.get("notes");
        check(notes.isArray() && notes.size()<=40);
        Set<String> keys=new HashSet<>(), urls=new HashSet<>();
        for (JsonNode n:notes) {
            exact(n,"key title topic url publishedAt source",NOTE);
            String k=safe(n,"key"), url=text(n,"url");
            check(LOCAL.matcher(k).matches() && keys.add(k));
            check(LINK.matcher(url).matches() && urls.add(url));
            check(!instant(n,"publishedAt").isAfter(observed));
            safe(n,"title"); safe(n,"topic"); safe(n,"source");
        }
    }

    static void check(boolean ok) {
        if(!ok) throw fail(400,"INVALID_OBSERVATION","请核对回流字段、原始时间、版本、来源和脱敏范围");
    }
    static String text(JsonNode obj,String key) {
        check(obj.path(key).isTextual());
        return obj.get(key).textValue();
    }
    static String safe(JsonNode obj,String key) {
        String v=text(obj,key);
        check(!v.isBlank() && v.length()<=128 && !SENSITIVE.matcher(Normalizer.normalize(v, Normalizer.Form.NFKC)).find());
        return v;
    }
    static Long number(JsonNode obj,String field,boolean nullable) {
        JsonNode value=obj.get(field);
        if (nullable && value!=null && value.isNull()) return null;
        check(value!=null && value.isIntegralNumber() && value.canConvertToLong() &&
                value.longValue()>=0 && value.longValue()<=999999999999L);
        return value.longValue();
    }
    private static Instant instant(JsonNode obj,String field) {
        try {
            OffsetDateTime t=OffsetDateTime.parse(text(obj,field));
            check(t.getOffset().equals(CN) && t.getNano()==0 && t.getYear()>=2020 && t.getYear()<2100);
            return t.toInstant();
        } catch(DateTimeParseException bad) {
            throw fail(400,"INVALID_OBSERVATION","请使用北京时间和明确时区");
        }
    }
    private static void exact(JsonNode obj,String attrs,List<String> values) {
        check(obj!=null && obj.isObject());
        String[] keys=attrs.split(" ");
        check(obj.size()==keys.length+values.size());
        for(String field:keys) check(obj.has(field));
        for(String field:values) number(obj,field,true);
    }
}
