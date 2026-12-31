package com.ruoyi.knowledge.personallibrary;

import static com.ruoyi.knowledge.personallibrary.LibraryData.JSON;
import static com.ruoyi.knowledge.personallibrary.LibraryData.check;
import static com.ruoyi.knowledge.personallibrary.LibraryData.payload;
import static com.ruoyi.knowledge.personallibrary.LibraryData.read;
import static org.mockito.Mockito.mock;

import com.ruoyi.knowledge.personallibrary.InboxModels.Entry;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Receipt;
import com.ruoyi.knowledge.personallibrary.LibraryModels.Row;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;

/** In-memory repository fixture. Round-trip persisted rows and receipts through the production codec. */
final class InboxTestSpace extends PersonalLibraryRepository {
    static final String SPACE = "space-test-85";
    private final Map<String, String> records = new HashMap<>();
    private final Map<String, String> operations = new HashMap<>();
    private final Map<String, String> fingerprints = new HashMap<>();
    long seq;

    InboxTestSpace() { super(mock(DataSource.class)); }
    @Override LibraryTransaction open(long user, String expected, boolean lock) {
        check(user == 7 && SPACE.equals(expected), "当前账号与空间不匹配", 403);
        return new LibraryTransaction(this, SPACE, seq, null);
    }
    @Override void publish(LibraryTransaction t) { seq = t.seq; }
    @Override Receipt replay(String space, String op, String hash) {
        check(SPACE.equals(space), "wrong owner", 403);
        if (!operations.containsKey(op)) { return null; }
        check(hash.equals(fingerprints.get(op)), "操作冲突", 409);
        return JSON.readValue(operations.get(op), Receipt.class);
    }
    @Override void remember(Receipt r, String hash) {
        operations.put(r.opId, JSON.writeValueAsString(r));
        fingerprints.put(r.opId, hash);
    }
    @Override void save(String space, Row row, long version, long changed) {
        check(SPACE.equals(space), "wrong owner", 403);
        String key = row.kind() + "/" + row.key();
        var old = records.get(key);
        check(old == null ? version == 0 : JSON.readTree(old).path("rowVersion").asLong() == version,
                "版本冲突", 409);
        records.put(key, payload(row));
    }
    @Override <T extends Row> T row(String space, String kind, String key, Class<T> type, boolean active) {
        check(SPACE.equals(space), "wrong owner", 403);
        String value = records.get(kind + "/" + key);
        check(value != null, "未找到记录", 404);
        var row = read(value, type);
        check(!active || row.trashedAt == null, "已回收", 409);
        return row;
    }
    @Override <T extends Row> List<T> rows(String space, String kind, Class<T> type) {
        check(SPACE.equals(space), "wrong owner", 403);
        var entries = new ArrayList<T>();
        records.forEach((key,value) -> {
            if (key.startsWith(kind + "/")) { entries.add(read(value, type)); }
        });
        return entries;
    }
    @Override Entry delivery(String space, String key) {
        return records.containsKey("inbox/" + key) ? row(space,"inbox",key,Entry.class,true) : null;
    }
    @Override Entry announced(String space, String edition) {
        return rows(space, "inbox", Entry.class).stream()
                .filter(e -> e.editionId.equals(edition) && !"REPAIR".equals(e.mode)).findFirst().orElse(null);
    }
    @Override void checkWork(String space, String work, String item, boolean create) {
        for (var row : rows(space,"inbox",Entry.class)) {
            var same = row.workKey.equals(work);
            check(same == row.itemId.equals(item) && !(same && create), "作品标识冲突", 409);
        }
    }
    @Override void unused(String space, String kind, String key) {
        check(!records.containsKey(kind + "/" + key), "标识冲突", 409);
    }
}
