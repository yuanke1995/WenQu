package com.wenqu.ai.service.ops;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.mapper.OpsCheckupReportMapper;
import com.wenqu.ai.model.Notification;
import com.wenqu.ai.model.OpsCheckupReport;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.org.NotificationService;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.util.TenantContext;
import com.wenqu.ai.vo.ops.OpsCheckupCheckVo;
import com.wenqu.ai.vo.ops.OpsCheckupHistoryRowVo;
import com.wenqu.ai.vo.ops.OpsCheckupReportVo;
import com.wenqu.ai.vo.ops.OpsCheckupTrendPointVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 系统巡检（运维保障）：一键把「这套平台现在还能不能正常服务」摸一遍，出一份入审计的报告。
 * <p>
 * 判据与 scripts/mac/check-enterprise.py 同源（审计链完整性、Redis 边界、供应商在位），
 * 但这里是<b>产品能力</b>而不是工程师的命令行——管理员不需要登服务器也能回答「现在平台健康吗」。
 * <p>
 * 各项互相独立：一项挂了不影响其余各项出结果（巡检本身不能成为第二个故障点）。
 * 级别：ok=正常 warn=要留意 fail=必须处理；overall 取最差项。
 * <p>
 * 报告<b>落库留存历史</b>：重启即丢的缓存回答不了运维真正的问题
 * ——「昨天 22 点那次失败长什么样」。落库后定时巡检、趋势与失败告警才有可回溯的底座；
 * 进程内 {@code lastReport} 只保留作数据库暂不可用时的兜底。
 *
 * @author yuanke
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OpsCheckupService {

    private final JdbcTemplate jdbc;
    private final AuditService audit;
    private final OpsCheckupChecks opsChecks;
    private final OpsCheckupReportMapper reportMapper;
    private final ObjectMapper objectMapper;
    private final NotificationService notificationService;
    private final ConfigService configService;

    private final AtomicReference<OpsCheckupReportVo> lastReport = new AtomicReference<>();


    /** 默认按手动触发 */
    public OpsCheckupReportVo run() {
        return run("manual");
    }

    /** 执行一次巡检并落库；返回与历史详情同口径的报告 */
    public OpsCheckupReportVo run(String trigger) {
        long start = System.currentTimeMillis();
        List<OpsCheckupCheckVo> checks = opsChecks.collect();

        String overall = "ok";
        long fail = 0, warn = 0;
        for (OpsCheckupCheckVo c : checks) {
            if ("fail".equals(c.level())) { overall = "fail";
            fail++;
            }
            else if ("warn".equals(c.level()) && !"fail".equals(overall)){ overall = "warn"; }
            if ("warn".equals(c.level())){ warn++; }
        }
        long took = System.currentTimeMillis() - start;
        LocalDateTime at = LocalDateTime.now();
        String id = UUID.randomUUID().toString();

        OpsCheckupReport row = new OpsCheckupReport();
        row.setId(id);
        // 平台视图下拦截器不加租户谓词；显式写入当前租户（无上下文回落 default），历史才分得清归属
        String tenant = TenantContext.current();
        row.setTenantId(tenant == null || tenant.isBlank() ? TenantContext.DEFAULT_TENANT : tenant);
        row.setAt(at);
        row.setTriggerType(trigger == null || trigger.isBlank() ? "manual" : trigger);
        row.setOverall(overall);
        row.setTookMs(took);
        row.setFailCount((int) fail);
        row.setWarnCount((int) warn);
        row.setChecksJson(serializeChecks(checks));
        row.setCreatedBy(RequestUser.SYSTEM.equals(RequestUser.uid()) ? null : RequestUser.uid());
        row.setCreateTime(at);
        try {
            reportMapper.insert(row);
        } catch (Exception e) {
            // 落库失败不能把巡检本身变成第二个故障点：报告仍返回，进程内缓存兜底
            log.warn("[OPS] 巡检报告落库失败（本次报告仅在进程内保留）：{}", e.getMessage());
        }

        OpsCheckupReportVo out = toReport(row, checks);
        lastReport.set(out);
        audit.record("[AUDIT] 系统巡检 id={} trigger={} overall={} fail={} warn={} tookMs={}",
                id, row.getTriggerType(), overall, fail, warn, took);
        alertIfNeeded(id, checks);
        return out;
    }

    /**
     * 定时巡检：逐租户跑一遍。
     * <p>系统线程没有租户上下文，单跑一次只会把报告写进 default；而登录安全态势这一项
     * 恰恰要看本租户的账号。逐租户绑定再跑，报告与告警才落在各自的租户里。
     */
    public void runScheduled() {
        for (String tenant : distinctTenants()) {
            try {
                TenantContext.as(tenant, () -> {
                    run("schedule");
                    return null;
                });
            } catch (Exception e) {
                log.warn("[OPS] 租户 {} 的定时巡检失败：{}", tenant, e.getMessage());
            }
        }
    }

    /** 最近一次报告（优先读库；库不可用时回落进程内缓存） */
    public OpsCheckupReportVo last() {
        try {
            return TenantContext.asPlatformIfSuper(() -> {
                OpsCheckupReport row = reportMapper.selectOne(new LambdaQueryWrapper<OpsCheckupReport>()
                        .orderByDesc(OpsCheckupReport::getAt).last("limit 1"));
                return row == null ? lastReport.get() : toReport(row, parseChecks(row.getChecksJson()));
            });
        } catch (Exception e) {
            log.warn("[OPS] 读取最近一次巡检报告失败，回落进程内缓存：{}", e.getMessage());
            return lastReport.get();
        }
    }

    /** 历史报告摘要（不含逐项 checks，避免列表把整份 JSON 拖下来） */
    public List<OpsCheckupHistoryRowVo> history(int days, int limit) {
        int d = Math.max(1, Math.min(90, days));
        int n = Math.max(1, Math.min(100, limit));
        LocalDateTime from = LocalDateTime.now().minusDays(d);
        return TenantContext.asPlatformIfSuper(() -> reportMapper.selectList(
                        new LambdaQueryWrapper<OpsCheckupReport>()
                                .ge(OpsCheckupReport::getAt, from)
                                .orderByDesc(OpsCheckupReport::getAt)
                                .last("limit " + n)))
                .stream().map(this::summary).collect(Collectors.toList());
    }

    /** 按天聚合趋势：每天跑了几次、失败/留意几次、平均耗时与最差结论 */
    public List<OpsCheckupTrendPointVo> trend(int days) {
        int d = Math.max(1, Math.min(30, days));
        LocalDateTime from = LocalDate.now().minusDays(d - 1L).atStartOfDay();
        List<OpsCheckupReport> rows = TenantContext.asPlatformIfSuper(() -> reportMapper.selectList(
                new LambdaQueryWrapper<OpsCheckupReport>()
                        .ge(OpsCheckupReport::getAt, from)
                        .orderByAsc(OpsCheckupReport::getAt)));
        Map<String, List<OpsCheckupReport>> byDay = rows.stream().collect(Collectors.groupingBy(
                r -> r.getAt().toLocalDate().toString(), LinkedHashMap::new, Collectors.toList()));
        List<OpsCheckupTrendPointVo> out = new ArrayList<>();
        for (Map.Entry<String, List<OpsCheckupReport>> e : byDay.entrySet()) {
            List<OpsCheckupReport> list = e.getValue();
            String overall = "ok";
            long failRuns = 0, warnRuns = 0, took = 0;
            for (OpsCheckupReport r : list) {
                if ("fail".equals(r.getOverall())) { overall = "fail";
                failRuns++;
                }
                else if ("warn".equals(r.getOverall()) && !"fail".equals(overall)){ overall = "warn"; }
                if ("warn".equals(r.getOverall())){ warnRuns++; }
                took += r.getTookMs() == null ? 0 : r.getTookMs();
            }
            out.add(new OpsCheckupTrendPointVo(
                    e.getKey(), list.size(), failRuns, warnRuns, overall,
                    list.isEmpty() ? 0 : took / list.size()));
        }
        out.sort(Comparator.comparing(OpsCheckupTrendPointVo::date));
        return out;
    }

    /** 单次报告详情（含 checks_json） */
    public OpsCheckupReportVo detail(String id) {
        return TenantContext.asPlatformIfSuper(() -> {
            OpsCheckupReport row = reportMapper.selectById(id);
            return row == null ? null : toReport(row, parseChecks(row.getChecksJson()));
        });
    }

    /** 删除超过保留期的报告（0 或负数 = 不清理） */
    public int purgeExpired(int days) {
        if (days <= 0){ return 0; }
        LocalDateTime before = LocalDateTime.now().minusDays(days);
        return TenantContext.asPlatform(() -> reportMapper.delete(
                new LambdaQueryWrapper<OpsCheckupReport>().lt(OpsCheckupReport::getAt, before)));
    }

    // ==================== 落库/读数辅助 ====================

    private void alertIfNeeded(String reportId, List<OpsCheckupCheckVo> checks) {
        try {
            if (!configService.getBoolean("ops.checkupAlertEnabled",
                    ConfigDefaults.OPS_CHECKUP_ALERT_ENABLED)){ return; }
            List<OpsCheckupCheckVo> failed = checks.stream().filter(c -> "fail".equals(c.level())).toList();
            if (failed.isEmpty()){ return; }
            String names = failed.stream().map(OpsCheckupCheckVo::name).collect(Collectors.joining("、"));
            String keys = failed.stream().map(OpsCheckupCheckVo::key).sorted().collect(Collectors.joining(","));
            notificationService.createForAdmins(new NotificationService.AdminNotice(Notification.TYPE_OPS_ALERT,
                    "系统巡检发现必须处理的问题",
                    "巡检项：" + names + "。打开「安全与运维 → 系统巡检」查看详情与处置建议。",
                    "ops", reportId, "ops:checkup:" + keys));
        } catch (Exception e) {
            log.warn("[OPS] 巡检告警发送失败（不影响巡检本身）：{}", e.getMessage());
        }
    }

    private String serializeChecks(List<OpsCheckupCheckVo> checks) {
        try {
            return objectMapper.writeValueAsString(checks);
        } catch (Exception e) {
            log.warn("[OPS] 巡检项序列化失败：{}", e.getMessage());
            return "[]";
        }
    }

    private List<OpsCheckupCheckVo> parseChecks(String json) {
        if (json == null || json.isBlank()){ return List.of(); }
        try {
            return objectMapper.readValue(json, new TypeReference<List<OpsCheckupCheckVo>>() { });
        } catch (Exception e) {
            log.warn("[OPS] 巡检项 JSON 解析失败：{}", e.getMessage());
            return List.of();
        }
    }

    private OpsCheckupReportVo toReport(OpsCheckupReport row, List<OpsCheckupCheckVo> checks) {
        return new OpsCheckupReportVo(
                row.getId(),
                row.getOverall(),
                row.getAt() == null ? null : row.getAt().toString(),
                row.getTriggerType(),
                row.getTookMs(),
                checks,
                row.getFailCount(),
                row.getWarnCount());
    }

    private OpsCheckupHistoryRowVo summary(OpsCheckupReport row) {
        return new OpsCheckupHistoryRowVo(
                row.getId(),
                row.getOverall(),
                row.getAt() == null ? null : row.getAt().toString(),
                row.getTriggerType(),
                row.getTookMs(),
                row.getFailCount(),
                row.getWarnCount());
    }

    /** 巡检逐租户跑：系统线程没有租户上下文，默认租户之外的历史/告警会丢 */
    private List<String> distinctTenants() {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        out.add(TenantContext.DEFAULT_TENANT);
        try {
            for (String t : jdbc.queryForList("select distinct tenant_id from c_ai_user", String.class)) {
                if (t != null && !t.isBlank()){ out.add(t); }
            }
        } catch (Exception e) {
            log.warn("[OPS] 租户清单查询失败，按 default 单租户巡检：{}", e.getMessage());
        }
        return List.copyOf(out);
    }

}
