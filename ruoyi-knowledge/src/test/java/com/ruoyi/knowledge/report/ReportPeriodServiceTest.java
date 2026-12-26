package com.ruoyi.knowledge.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.report.ReportPeriod.Clock;
import com.ruoyi.knowledge.report.ReportPeriod.PeriodSales;
import com.ruoyi.knowledge.report.ReportPeriod.Quality;
import com.ruoyi.knowledge.report.ReportPeriod.QuestionCounts;
import com.ruoyi.knowledge.report.mapper.ReportPeriodMapper;
import java.time.LocalDate;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class ReportPeriodServiceTest {
    private static final LocalDate TODAY = LocalDate.parse("2026-12-26");

    @Test
    void completePeriodsUseBeijingBoundaries() {
        var day = ReportPeriodService.window("day", "2026-12-25", TODAY);
        assertEquals(LocalDate.parse("2026-12-24"), day.previousStart());
        assertEquals(Instant.parse("2026-12-24T16:00:00Z").toEpochMilli(), day.startMs());
        assertEquals(Instant.parse("2026-12-25T16:00:00Z").toEpochMilli(), day.endExclusiveMs());
        var week = ReportPeriodService.window("week", "2026-12-20", TODAY);
        assertEquals(LocalDate.parse("2026-12-07"), week.previousStart());
        assertEquals(LocalDate.parse("2026-12-14"), week.start());
        var month = ReportPeriodService.window("month", "2024-02-29", TODAY);
        assertEquals(LocalDate.parse("2024-01-01"), month.previousStart());
        assertEquals(LocalDate.parse("2024-02-01"), month.start());
        assertEquals(LocalDate.parse("2024-03-01"), month.endExclusive());
    }

    @Test
    void rejectsInvalidOrOpenPeriods() {
        for (String end : List.of("2026-12-26", "2026-12-27", "2026-02-29", "2026-2-01", "20261225")) {
            assertThrows(ServiceException.class, () -> ReportPeriodService.window("day", end, TODAY));
        }
        for (String kind : List.of("week", "month", "other")) {
            assertThrows(ServiceException.class, () -> ReportPeriodService.window(kind, "2026-12-25", TODAY));
        }
    }

    @Test
    void combinesDisjointStockAndCorrectlyHandlesEmptyGroups() {
        var mapper = mock(ReportPeriodMapper.class);
        var service = new ReportPeriodService(mapper);
        when(mapper.clock()).thenReturn(new Clock("2026-12-26T05:00:00", 480));
        when(mapper.questions(any())).thenReturn(new QuestionCounts(9, 4, 7, 3, 2, 0));
        when(mapper.quality(any())).thenReturn(List.of(
                new Quality(true, 3, 3, 3, 3, 1, 2, 1, 0, 0),
                new Quality(false, 4, 4, 3, 2, 3, 1, 1, 2, 1)));
        when(mapper.sales(any())).thenReturn(List.of(new PeriodSales(true, 3, 2, 1, 0)));
        var snapshot = service.read("day", "2026-12-25");
        assertEquals(7, snapshot.overall().questions());
        assertEquals(4, snapshot.overall().kp());
        assertEquals(1, snapshot.newQuality().kp());
        assertEquals(3, snapshot.sales().successfulCount());
        assertEquals(0, snapshot.previousSales().successfulCount());
        when(mapper.questions(any())).thenReturn(new QuestionCounts(9, 0, 0, 0, 0, 0));
        when(mapper.quality(any())).thenReturn(List.of());
        assertEquals(0, service.read("day", "2026-12-25").newQuality().questions());
    }

    @Test
    void inconsistentTimeAndCountsCannotBePublishedAsZero() {
        var mapper = mock(ReportPeriodMapper.class);
        var service = new ReportPeriodService(mapper);
        when(mapper.clock()).thenReturn(new Clock("2026-12-26T05:00:00", 0));
        assertThrows(ServiceException.class, () -> service.read("day", "2026-12-25"));
        when(mapper.clock()).thenReturn(new Clock("2026-12-26T05:00:00", 480));
        when(mapper.questions(any())).thenReturn(new QuestionCounts(9, 4, 7, 3, 2, 0));
        assertThrows(ServiceException.class, () -> service.read("day", "2026-12-25"));
    }
}
