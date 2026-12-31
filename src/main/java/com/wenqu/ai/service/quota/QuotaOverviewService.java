package com.wenqu.ai.service.quota;

import java.util.List;
import org.springframework.stereotype.Service;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.quota.QuotaDimension;
import com.wenqu.ai.quota.QuotaPolicyResolver;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.util.TenantContext;
import com.wenqu.ai.vo.quota.QuotaDenialOverviewVo;
import com.wenqu.ai.vo.quota.QuotaDenialVo;
import com.wenqu.ai.vo.quota.QuotaOverviewVo;
import lombok.RequiredArgsConstructor;

/**
 * 配额总览编排：租户聚合 + 各主体用量 + 平台默认 + 429 拒绝统计 + 挂起中的 Run。
 * <p>数据组装分别委托给 {QuotaSubjectUsageService / QuotaDefaultsService / QuotaDenialStatsService /
 * QuotaWaitingRunService}，本类只管租户解析与权限收口。
 */
@Service
@RequiredArgsConstructor
public class QuotaOverviewService {

    private final QuotaSubjectUsageService subjectUsageService;
    private final QuotaDefaultsService defaultsService;
    private final QuotaDenialStatsService denialStatsService;
    private final QuotaWaitingRunService waitingRunService;
    private final QuotaPolicyResolver policyResolver;

    public QuotaOverviewVo overview(String requestedTenant) {
        String tenantId = resolveTenant(requestedTenant);
        return TenantContext.as(tenantId, () -> build(tenantId));
    }

    private QuotaOverviewVo build(String tenantId) {
        QuotaSubjectUsageService.SubjectUsage usage = subjectUsageService.usageOf(tenantId);
        int tenantConcLimit = effective(QuotaDimension.CONCURRENCY_RUN, "tenant", tenantId, tenantId).limit();
        int tenantSuspLimit = effective(QuotaDimension.SUSPENDED_RUN, "tenant", tenantId, tenantId).limit();
        return new QuotaOverviewVo(tenantId, usage.tenantConcurrencyUsed(), tenantConcLimit,
                usage.tenantSuspendedUsed(), tenantSuspLimit, usage.subjects(), denialStatsService.denied7d(),
                defaultsService.platformDefaults(), denialStatsService.deniedByDimension(),
                waitingRunService.waitingRuns());
    }

    /** 429 拒绝明细（近 N 天，默认 7；最长 30）。 */
    public List<QuotaDenialVo> denials(String requestedTenant, int days) {
        String tenantId = resolveTenant(requestedTenant);
        int span = Math.max(1, Math.min(30, days <= 0 ? 7 : days));
        return TenantContext.as(tenantId, () -> denialStatsService.denials(span));
    }

    /** 429 拒绝详情汇总（近 N 天，默认 7；最长 30）。 */
    public QuotaDenialOverviewVo denialOverview(String requestedTenant, int days) {
        String tenantId = resolveTenant(requestedTenant);
        int span = Math.max(1, Math.min(30, days <= 0 ? 7 : days));
        return TenantContext.as(tenantId, () -> denialStatsService.overview(span));
    }

    private QuotaPolicyResolver.Effective effective(String dimension, String type, String id, String tenantId) {
        int platform = policyResolver.platformRunLimit(dimension, type);
        return policyResolver.effectiveRun(dimension, type, id, tenantId, platform);
    }

    private static String resolveTenant(String requested) {
        String own = TenantContext.current();
        String t = requested != null && !requested.isBlank() ? requested.trim() : own;
        if (t == null || t.isBlank()) {
            throw new BizException(400, "缺少租户 ID");
        }
        if (!RequestUser.superadmin() && (own == null || !own.equals(t))) {
            throw new BizException(403, "只能查看本租户的配额总览");
        }
        return t;
    }
}
