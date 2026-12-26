package com.ruoyi.web.controller.knowledge;

import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.knowledge.report.ReportPeriod;
import com.ruoyi.knowledge.report.ReportPeriodService;
import com.ruoyi.web.core.docs.CoreApi;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Set;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 授权报表只读取汇总结果，发布明细仍由发布台单独鉴权。 */
@RestController
@RequestMapping("/knowledge/reports")
public class KbReportController {
    private static final Set<String> FIELDS = Set.of("kind", "end");
    private final ReportPeriodService reports;

    public KbReportController(ReportPeriodService reports) {
        this.reports = reports;
    }

    @GetMapping("/period")
    @PreAuthorize("@ss.hasPermi('knowledge:question:list') && @ss.hasPermi('knowledge:kp:list')"
            + " && @ss.hasPermi('knowledge:product:list')"
            + " && (@ss.hasRole('kb_cli_codex_materials') || @ss.hasPermi('knowledge:publication:all'))")
    @CoreApi(value = "report.period", response = ReportPeriod.Snapshot.class, published = false)
    public AjaxResult period(@RequestParam(value = "kind", required = false) String kind,
            @RequestParam(value = "end", required = false) String end, HttpServletRequest request) {
        var params = request.getParameterMap();
        if (!params.keySet().equals(FIELDS) || params.values().stream().anyMatch(values -> values.length != 1)) {
            return AjaxResult.error(400, "只接受单个周期类型和期末日期");
        }
        return AjaxResult.success(reports.read(kind, end));
    }
}
