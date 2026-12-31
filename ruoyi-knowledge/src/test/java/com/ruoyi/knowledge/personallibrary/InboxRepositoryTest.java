package com.ruoyi.knowledge.personallibrary;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.personallibrary.InboxModels.Entry;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;

class InboxRepositoryTest {
    private static ResultSet rows(List<String> records) throws Exception {
        var rs = mock(ResultSet.class);
        var meta = mock(ResultSetMetaData.class);
        when(meta.getColumnCount()).thenReturn(1);
        when(rs.getMetaData()).thenReturn(meta);
        var iterator = records.iterator();
        when(rs.next()).thenAnswer(invocation -> iterator.hasNext());
        when(rs.getString(1)).thenAnswer(invocation -> iterator.next());
        return rs;
    }

    @Test void pageUsesTwoBoundJdbcStatementsForTenTwentyAndEmptyPage() throws Exception {
        var queries = new ArrayList<String>();
        for (var size : List.of(10,20,50)) {
            var source = mock(DataSource.class);
            var connection = mock(Connection.class);
            when(source.getConnection()).thenReturn(connection);
            var count = mock(PreparedStatement.class);
            var page = mock(PreparedStatement.class);
            var total = rows(List.of());
            when(total.next()).thenReturn(true,false);
            when(total.getLong(1)).thenReturn(22L);
            when(count.executeQuery()).thenReturn(total);
            var records = new ArrayList<String>();
            int number = size == 50 ? 2 : 1;
            for (int i=0; i<(number==1 ? size : 0); ++i) {
                var e = new Entry();
                e.deliveryId = "in-" + i;
                records.add(LibraryData.payload(e));
            }
            var result = rows(records);
            when(page.executeQuery()).thenReturn(result);
            when(connection.prepareStatement(anyString())).thenAnswer(call -> {
                String sql = call.getArgument(0);
                queries.add(sql);
                return sql.startsWith("SELECT COUNT") ? count : page;
            });
            var db = new PersonalLibraryRepository(source);
            var output = db.inbox("space",number,size,"PENDING",null);
            assertEquals(22,output.total());
            assertEquals(records.size(),output.rows().size());
            verify(connection,times(2)).prepareStatement(anyString());
            verify(page).setString(1,"space");
            verify(page).setString(2,"PENDING");
            verify(page).setObject(3,size);
            verify(page).setObject(4,(number-1)*size);
        }
        assertEquals(6,queries.size());
        assertEquals(2,queries.stream().distinct().count());
        assertTrue(queries.get(1).contains("ORDER BY changed_seq DESC,record_id DESC LIMIT ? OFFSET ?"));
        assertTrue(queries.stream().allMatch(q -> q.contains("space_id=? AND kind='inbox'")));
        java.nio.file.Files.writeString(java.nio.file.Path.of("target","inbox-query85.json"),
                LibraryData.JSON.writeValueAsString(queries.subList(0,2)));
    }

    @Test void invalidStatusPageAndLimitNeverQueryAnotherSpace() {
        var source = mock(DataSource.class);
        var db = new PersonalLibraryRepository(source);
        assertThrows(ServiceException.class, () -> db.inbox("s",1,50,"DELETED",null));
        assertThrows(ServiceException.class, () -> db.inbox("s",0,50,null,null));
        assertThrows(ServiceException.class, () -> db.inbox("s",1,101,null,null));
        assertThrows(ServiceException.class, () -> db.inbox("s",1,50,null,"  "));
        verifyNoInteractions(source);
    }
}
