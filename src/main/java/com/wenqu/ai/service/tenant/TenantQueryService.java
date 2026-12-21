package com.wenqu.ai.service.tenant;

import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.TenantMapper;
import com.wenqu.ai.mapper.TenantStatsMapper;
import com.wenqu.ai.model.Tenant;
import com.wenqu.ai.util.TenantContext;
import com.wenqu.ai.vo.tenant.TenantDetailVo;
import com.wenqu.ai.vo.tenant.TenantOverviewVo;
import com.wenqu.ai.vo.tenant.TenantPlanLimitsVo;
import com.wenqu.ai.vo.tenant.TenantRowVo;
import com.wenqu.ai.vo.tenant.TenantUsageVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 租户管理端只读视图：清单（含成员数/本月用量）、平台概览、详情、用量与套餐上限。
 *
 * <p>跨租户统计一律显式走平台视图；写操作（开通/启停/归档/成员归属）留在 {@link TenantService}。
 *
 * @author yuanke
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TenantQueryService {

    private final TenantMapper tenantMapper;
    private final TenantStatsMapper statsMapper;

    /**
     * 租户清单（含成员数），管理页用。
     * <p>整段跑在平台视图里：成员数要跨租户统计 {@code c_ai_user}，不切视图就只数得见自己一家。
     */
    public List<TenantRowVo> listWithCounts() {
        return TenantContext.asPlatform(this::listWithCountsPlatformView);
    }

    private List<TenantRowVo> listWithCountsPlatformView() {
        List<Tenant> tenants = tenantMapper.selectList(
                new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<Tenant>().orderByAsc("create_time"));
        Map<String, Long> counts = loadMemberCounts();
        Map<String, Long> tokens = loadMonthTokens();
        List<TenantRowVo> out = new ArrayList<>();
        for (Tenant t : tenants) {
            out.add(toRow(t, counts, tokens));
        }
        return out;
    }

    private Map<String, Long> loadMemberCounts() {
        Map<String, Long> counts = new LinkedHashMap<>();
        try {
            for (Map<String, Object> row : tenantMapper.memberCounts()) {
                Object k = row.get("tenantId");
                Object c = row.get("members");
                if (k != null){ counts.put(String.valueOf(k), c instanceof Number n ? n.longValue() : 0L); }
            }
        } catch (Exception e) {
            log.warn("[TENANT] 成员数统计失败（清单照出，计数留空）: {}", e.toString());
        }
        return counts;
    }

    private Map<String, Long> loadMonthTokens() {
        Map<String, Long> tokens = new LinkedHashMap<>();
        try {
            for (Map<String, Object> row : statsMapper.tokensByTenantThisMonth()) {
                Object k = row.get("tenantId");
                Object v = row.get("tokens");
                if (k != null){ tokens.put(String.valueOf(k), v instanceof Number n ? n.longValue() : 0L); }
            }
        } catch (Exception e) {
            log.warn("[TENANT] 本月用量统计失败（清单照出，用量留空）: {}", e.toString());
        }
        return tokens;
    }

    private static TenantRowVo toRow(Tenant t, Map<String, Long> counts, Map<String, Long> tokens) {
        return new TenantRowVo(
                t.getId(),
                t.getName(),
                t.getStatus() == null ? 1 : t.getStatus(),
                t.getContact() == null ? "" : t.getContact(),
                t.getNote() == null ? "" : t.getNote(),
                t.getBrandName() == null ? "" : t.getBrandName(),
                t.getBrandLogo() == null ? "" : t.getBrandLogo(),
                t.getBrandColor() == null ? "" : t.getBrandColor(),
                t.getLoginHint() == null ? "" : t.getLoginHint(),
                t.getPlan() == null ? "standard" : t.getPlan(),
                t.getDomain() == null ? "" : t.getDomain(),
                t.getArchiveTime() == null ? "" : t.getArchiveTime().toString(),
                t.getArchiveBy() == null ? "" : t.getArchiveBy(),
                counts.getOrDefault(t.getId(), 0L),
                tokens.getOrDefault(t.getId(), 0L),
                t.getCreateTime() == null ? "" : t.getCreateTime().toString());
    }

    /** 平台首页指标：租户总量、启停归档、待审申请、本月新增 */
    public TenantOverviewVo overview() {
        return new TenantOverviewVo(
                statsMapper.countAllTenants(),
                statsMapper.countActiveTenants(),
                statsMapper.countSuspendedTenants(),
                statsMapper.countArchivedTenants(),
                statsMapper.countPendingRequests(),
                statsMapper.countNewTenantsThisMonth(),
                statsMapper.oldestPendingHours());
    }

    /** 租户详情：注册信息 + 品牌 + 套餐 + 计数（平台视图，跨租户统计是显式平台动作） */
    public TenantDetailVo detail(String id) {
        Tenant t = tenantMapper.selectById(id);
        if (t == null){ throw new BizException("租户不存在：" + id); }
        UsageMetrics u = usageOf(id);
        String plan = TenantService.normalizePlan(t.getPlan());
        return new TenantDetailVo(
                t.getId(),
                t.getName(),
                t.getStatus() == null ? 1 : t.getStatus(),
                t.getContact() == null ? "" : t.getContact(),
                t.getNote() == null ? "" : t.getNote(),
                plan,
                t.getDomain() == null ? "" : t.getDomain(),
                t.getSsoRequested() != null && t.getSsoRequested() == 1,
                t.getBrandName() == null ? "" : t.getBrandName(),
                t.getBrandLogo() == null ? "" : t.getBrandLogo(),
                t.getBrandColor() == null ? "" : t.getBrandColor(),
                t.getLoginHint() == null ? "" : t.getLoginHint(),
                t.getArchiveTime() == null ? "" : t.getArchiveTime().toString(),
                t.getArchiveBy() == null ? "" : t.getArchiveBy(),
                t.getCreateTime() == null ? "" : t.getCreateTime().toString(),
                u.members(),
                u.knowledgeBases(),
                u.documents(),
                u.sessions(),
                u.tokensThisMonth(),
                u.lastActive(),
                planLimits(t.getPlan()));
    }

    /** 租户维度用量（成员 / 知识库 / 文档 / 会话 / 本月 tokens / 最近活跃） */
    public TenantUsageVo usage(String id) {
        Tenant t = tenantMapper.selectById(id);
        if (t == null){ throw new BizException("租户不存在：" + id); }
        UsageMetrics u = usageOf(id);
        return new TenantUsageVo(
                u.members(),
                u.knowledgeBases(),
                u.documents(),
                u.sessions(),
                u.tokensThisMonth(),
                u.lastActive(),
                TenantService.normalizePlan(t.getPlan()),
                planLimits(t.getPlan()));
    }

    private record UsageMetrics(long members, long knowledgeBases, long documents,
                                long sessions, long tokensThisMonth, String lastActive) {
    }

    private UsageMetrics usageOf(String id) {
        // 跨租户经营数据：显式平台视图，避免租户拦截器给 c_ai_user/usage_log 叠加当前租户谓词而数错
        return TenantContext.asPlatform(() -> {
            long members = statsMapper.countByTenant("c_ai_user", id);
            long knowledgeBases = statsMapper.countByTenant("c_ai_knowledge_base", id);
            long documents = statsMapper.countByTenant("c_ai_document", id);
            long sessions = statsMapper.countByTenant("c_ai_session", id);
            long tokensThisMonth = statsMapper.tokensThisMonth(id);
            Object last = statsMapper.lastActiveAt(id);
            return new UsageMetrics(members, knowledgeBases, documents, sessions, tokensThisMonth,
                    last == null ? "" : String.valueOf(last));
        });
    }

    /** 套餐档位：成员上限。trial 用于试用，dedicated 用于专属部署口径 */
    public TenantPlanLimitsVo planLimits(String plan) {
        String p = TenantService.normalizePlan(plan);
        return switch (p) {
            case "trial" -> new TenantPlanLimitsVo("试用", 10);
            case "dedicated" -> new TenantPlanLimitsVo("专属", 1000);
            default -> new TenantPlanLimitsVo("标准", 100);
        };
    }
}
