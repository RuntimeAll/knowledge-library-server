package com.ruoyi.knowledge.report.mapper;

import com.ruoyi.knowledge.report.ReportPeriod.Acceptance;
import com.ruoyi.knowledge.report.ReportPeriod.Clock;
import com.ruoyi.knowledge.report.ReportPeriod.Coverage;
import com.ruoyi.knowledge.report.ReportPeriod.Growth;
import com.ruoyi.knowledge.report.ReportPeriod.PeriodSales;
import com.ruoyi.knowledge.report.ReportPeriod.Products;
import com.ruoyi.knowledge.report.ReportPeriod.Quality;
import com.ruoyi.knowledge.report.ReportPeriod.QuestionCounts;
import com.ruoyi.knowledge.report.ReportPeriod.Window;
import java.util.List;

/** 工作汇报只读聚合。只接收服务端校验并换算后的时间边界。 */
public interface ReportPeriodMapper {
    Clock clock();

    QuestionCounts questions(Window window);

    List<Quality> quality(Window window);

    List<Coverage> coverage(Window window);

    Acceptance acceptance(Window window);

    Growth questionTypes(Window window);

    Growth points(Window window);

    Growth works(Window window);

    Products products(Window window);

    List<PeriodSales> sales(Window window);
}
