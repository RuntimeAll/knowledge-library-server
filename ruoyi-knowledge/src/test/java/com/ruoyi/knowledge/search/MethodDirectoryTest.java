package com.ruoyi.knowledge.search;

import com.ruoyi.common.exception.ServiceException;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class MethodDirectoryTest {
    private static final String CODE = "MATH_TOTAL_DIFF";

    @Test void explicitCodeNeverRequiresLiteralStemMatch() {
        var req = FindRequest.parse(Map.of("text", CODE, "filters",
                Map.of("subject", "MATH", "methodCode", CODE, "methodRole", "MAIN")));
        var intent = FindIntent.parse(req, null);
        assertNull(intent.unresolved());
        assertTrue(intent.keywords().isEmpty());
        assertEquals(List.of("METHOD_CODE"), intent.conditions().stream().map(FindIntent.Condition::key).toList());
    }

    @Test void onlyValidCodesAndBoundedCursors() {
        var service = new MethodDirectory(new JdbcTemplate());
        assertThrows(ServiceException.class, () -> service.examples("MATH", "任意", "0", 1, null));
        assertThrows(ServiceException.class, () -> service.examples("MATH", CODE, "-1", 1, null));
        assertThrows(ServiceException.class, () -> service.examples("MATH", CODE, "0", 31, null));
    }

    @Test void doNotExposeDraftOrSupersededRowsByDefault() {
        var db = new JdbcTemplate() {
            @Override
            public <T> List<T> query(String sql, RowMapper<T> mapper, Object... args) {
                assertTrue(sql.contains("c.current_revision_id=r.id"));
                assertTrue(sql.contains("n.solution_version>s.solution_version"));
                assertTrue(sql.contains("BINARY q.create_by") && sql.contains("BINARY s.create_by"));
                assertArrayEquals(new Object[]{"MATH", CODE, 0L, null, null, 21}, args);
                return List.of();
            }
        };
        var page = new MethodDirectory(db).examples("MATH", CODE, "0", 20, null);
        assertEquals("", page.next());
        assertTrue(page.items().isEmpty());
    }

    @Test void ordinaryLookupCannotPromoteOrSuggestCandidates() {
        var db = new JdbcTemplate() {
            @Override
            public <T> List<T> query(String sql, RowMapper<T> mapper, Object... args) {
                assertTrue(sql.contains("a.status='VERIFIED'") && sql.contains("m.status='ACTIVE'"));
                assertEquals(false, args[1]);
                return List.of();
            }
        };
        assertTrue(new MethodDirectory(db).lookup("MATH", "总量差法", false).isEmpty());
    }
}
