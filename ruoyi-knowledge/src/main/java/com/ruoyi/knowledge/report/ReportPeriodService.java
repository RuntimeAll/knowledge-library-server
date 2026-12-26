package com.ruoyi.knowledge.report;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.knowledge.report.ReportPeriod.Clock;
import com.ruoyi.knowledge.report.ReportPeriod.PeriodSales;
import com.ruoyi.knowledge.report.ReportPeriod.Quality;
import com.ruoyi.knowledge.report.ReportPeriod.QuestionCounts;
import com.ruoyi.knowledge.report.ReportPeriod.Sales;
import com.ruoyi.knowledge.report.ReportPeriod.Snapshot;
import com.ruoyi.knowledge.report.ReportPeriod.Window;
import com.ruoyi.knowledge.report.mapper.ReportPeriodMapper;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** 报表以同一次读到的现存记录计算两期，历史库存变动由独立回执证明。 */
@Service
public class ReportPeriodService {
    private static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");
    private static final String INVALID_PERIOD = "请选择已结束的自然日、周或月";
    private final ReportPeriodMapper mapper;

    public ReportPeriodService(ReportPeriodMapper mapper) {
        this.mapper = mapper;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, timeout = 30)
    public Snapshot read(String kind, String end) {
        Window window = window(kind, end, LocalDate.now(BEIJING));
        Clock clock = mapper.clock();
        if (clock.offsetMinutes() != 480
                || LocalDateTime.parse(clock.readAt()).toLocalDate().isBefore(window.endExclusive())) {
            throw new ServiceException("统计时区或读取时间待核", 503);
        }
        QuestionCounts questions = mapper.questions(window);
        List<Quality> groups = mapper.quality(window);
        Quality current = quality(groups, true);
        Quality stock = combine(quality(groups, false), current);
        if (questions.closing() - questions.opening() != questions.added()
                || stock.questions() != questions.closing() || current.questions() != questions.added()) {
            throw new ServiceException("题库统计分组不一致", 503);
        }
        List<PeriodSales> sales = mapper.sales(window);
        return new Snapshot("kb-report-period/v1", kind, clock.readAt(), "+08:00",
                window.previousStart(), window.start(), window.endExclusive(), questions, stock, current,
                mapper.coverage(window), mapper.acceptance(window), mapper.questionTypes(window),
                mapper.points(window), mapper.works(window), mapper.products(window),
                sales(sales, true), sales(sales, false));
    }

    static Window window(String kind, String end, LocalDate today) {
        if (kind == null || end == null || !end.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) {
            throw new ServiceException(INVALID_PERIOD, 400);
        }
        LocalDate last;
        try {
            last = LocalDate.parse(end);
        } catch (DateTimeParseException ex) {
            throw new ServiceException(INVALID_PERIOD, 400);
        }
        if (!last.isBefore(today) || last.getYear() < 1001) {
            throw new ServiceException(INVALID_PERIOD, 400);
        }
        LocalDate until = last.plusDays(1);
        LocalDate start;
        LocalDate previous;
        switch (kind) {
            case "day" -> {
                start = last;
                previous = last.minusDays(1);
            }
            case "week" -> {
                if (last.getDayOfWeek() != DayOfWeek.SUNDAY) {
                    throw new ServiceException(INVALID_PERIOD, 400);
                }
                start = until.minusWeeks(1);
                previous = start.minusWeeks(1);
            }
            case "month" -> {
                if (until.getDayOfMonth() != 1) {
                    throw new ServiceException(INVALID_PERIOD, 400);
                }
                start = until.minusMonths(1);
                previous = start.minusMonths(1);
            }
            default -> throw new ServiceException(INVALID_PERIOD, 400);
        }
        return new Window(previous, start, until, millis(previous), millis(start), millis(until));
    }

    private static long millis(LocalDate date) {
        return date.atStartOfDay(BEIJING).toInstant().toEpochMilli();
    }

    private static Quality quality(List<Quality> groups, boolean current) {
        return groups.stream().filter(row -> row.current() == current).findFirst()
                .orElseGet(() -> new Quality(current, 0, 0, 0, 0, 0, 0, 0, 0, 0));
    }

    private static Quality combine(Quality previous, Quality current) {
        return new Quality(false, previous.questions() + current.questions(), previous.stem() + current.stem(),
                previous.exercises() + current.exercises(), previous.answer() + current.answer(),
                previous.kp() + current.kp(), previous.images() + current.images(),
                previous.linkedImages() + current.linkedImages(), previous.ready() + current.ready(),
                previous.level() + current.level());
    }

    private static Sales sales(List<PeriodSales> groups, boolean current) {
        return groups.stream().filter(row -> row.current() == current)
                .map(row -> new Sales(row.successfulCount(), row.signedCount(),
                        row.successfulWithoutPeriodSoldAt(), row.signedWithoutPeriodSuccess()))
                .findFirst().orElseGet(() -> new Sales(0, 0, 0, 0));
    }
}
