package com.wenqu.ai.service.auditapi;

import com.wenqu.ai.common.BizException;
import com.wenqu.ai.config.AdminGuard;
import com.wenqu.ai.dto.AuditQuery;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.service.ops.AuditService;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.util.TenantContext;
import com.wenqu.ai.vo.audit.AuditPageVo;
import com.wenqu.ai.vo.audit.AuditVerifyVo;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import com.wenqu.ai.service.ops.AuditService.TimeRange;

/** 统一审计事件查询、CSV 导出与哈希链校验编排。 */
@Service
@RequiredArgsConstructor
public class AuditWebService {

    private final AuditService auditService;
    private final AdminGuard adminGuard;

    public ResultJson<AuditPageVo> list(AuditQuery query, HttpServletRequest request) {
        if (!adminGuard.requirePermission(request, "audit:read")){ return ResultJson.error("审计事件仅管理员可查"); }
        TimeRange range = rangeOf(query.getDays());
        String t = crossTenant(query.getTenant());
        AuditService.AuditFilter f = new AuditService.AuditFilter(range.from(), range.to(),
                blankToNull(query.getActor()), query.getTarget(), blankToNull(query.getAction()),
                query.getKeyword(), t, query.getPage(), query.getSize());
        if (t == null) {
            return ResultJson.ok(auditService.query(f));
        }
        return ResultJson.ok(TenantContext.asPlatform(() -> auditService.query(f)));
    }

    public void export(AuditQuery query, HttpServletRequest request, HttpServletResponse response) throws IOException {
        int days = query.getDays();
        String actor = query.getActor();
        String action = query.getAction();
        String keyword = query.getKeyword();
        String tenant = query.getTenant();
        if (!adminGuard.requirePermission(request, "audit:read")) {
            response.setStatus(403);
            response.getWriter().write("审计事件仅管理员可导出");
            return;
        }
        TimeRange range = rangeOf(days);
        response.setContentType("text/csv;charset=UTF-8");
        response.setHeader("Content-Disposition",
                "attachment; filename=\"wenqu-audit-" + LocalDate.now() + ".csv\"");
        Writer w = new OutputStreamWriter(response.getOutputStream(), StandardCharsets.UTF_8);
        String t = crossTenant(tenant);
        AuditService.AuditFilter f = new AuditService.AuditFilter(range.from(), range.to(),
                blankToNull(actor), null, blankToNull(action), keyword, t, 1, 200);
        long rows = t == null
                ? auditService.exportCsv(f, w)
                : TenantContext.asPlatform(() -> {
                    try {
                        return auditService.exportCsv(f, w);
                    } catch (IOException e) {
                        throw new IllegalStateException(e);
                    }
                });
        auditService.record("导出审计事件 operator={} days={} rows={}", requestUid(), days, rows);
        w.flush();
    }

    public ResultJson<AuditVerifyVo> verify(int maxRows, HttpServletRequest request) {
        if (!adminGuard.requirePermission(request, "audit:verify")){ return ResultJson.error("仅管理员可校验审计链"); }
        List<Map<String, Object>> problems = auditService.verify(maxRows);
        return ResultJson.ok(new AuditVerifyVo(problems.isEmpty(), problems, auditService.droppedCount()));
    }

    private static TimeRange rangeOf(int days) {
        int d = Math.max(1, Math.min(3650, days));
        return new TimeRange(LocalDate.now().minusDays(d - 1L).atStartOfDay(), LocalDateTime.now());
    }

    private static String blankToNull(String v) {
        return v == null || v.isBlank() ? null : v.trim();
    }

    private static String crossTenant(String tenant) {
        if (tenant == null || tenant.isBlank()){ return null; }
        if (!RequestUser.superadmin()) {
            throw new BizException("跨租户审阅审计事件仅平台级管理员可用");
        }
        return tenant.trim();
    }

    private static String requestUid() {
        try {
            return RequestUser.uid();
        } catch (Exception e) {
            return "unknown";
        }
    }
}
