package com.ruoyi.knowledge.report;

import com.fasterxml.jackson.annotation.JsonFormat;
import java.time.LocalDate;
import java.util.List;

/** 只读报表的数据契约。日期边界均取北京时间，区间左闭右开。 */
public final class ReportPeriod {
    private ReportPeriod() {
    }

    /** DATETIME 列用自然日，作品及版本的 created_at 用同一边界对应的毫秒时间戳。 */
    public record Window(LocalDate previousStart, LocalDate start, LocalDate endExclusive,
            long previousStartMs, long startMs, long endExclusiveMs) {
    }

    public record Clock(String readAt, int offsetMinutes) {
    }

    /** 公共题主表的现存行，按创建时间回查，含草稿。 */
    public record QuestionCounts(long physical, long opening, long closing, long added,
            long previousAdded, long unknownCreationDate) {
    }

    /** current 为本期组，其余组为本期开始前创建的现存题。 */
    public record Quality(boolean current, long questions, long stem, long exercises, long answer,
            long kp, long images, long linkedImages, long ready, long level) {
    }

    /** 按学科区分期末前创建的现存题及其中的本期新增题。 */
    public record Coverage(String subject, long questions, long linked, long validChapter,
            long added, long addedLinked, long addedValidChapter) {
    }

    public record Acceptance(int accounts, long physical, long stock, long added, long previousAdded) {
    }

    /** 本期、上期新增以及按创建时间回查的现存量。 */
    public record Growth(long current, long previous, long undated, long closing, long opening) {
    }

    public record Products(long files, long previousFiles, long firstFiles, long versions, long previousVersions) {
    }

    /** 一个周期内，按发布编号去重后的签发核对结果。 */
    public record PeriodSales(boolean current, long successfulCount, long signedCount,
            long successfulWithoutPeriodSoldAt, long signedWithoutPeriodSuccess) {
    }

    public record Sales(long successfulCount, long signedCount,
            long successfulWithoutPeriodSoldAt, long signedWithoutPeriodSuccess) {
    }

    /** 同一只读事务的结果，仅返回汇总数据。 */
    public record Snapshot(String schemaVersion, String kind, String readAt, String timeZone,
            @JsonFormat(shape = JsonFormat.Shape.STRING) LocalDate previousStart,
            @JsonFormat(shape = JsonFormat.Shape.STRING) LocalDate start,
            @JsonFormat(shape = JsonFormat.Shape.STRING) LocalDate endExclusive,
            QuestionCounts questions, Quality overall, Quality newQuality, List<Coverage> coverage,
            Acceptance acceptance, Growth questionTypes, Growth points, Growth works,
            Products products, Sales sales, Sales previousSales) {
    }
}
