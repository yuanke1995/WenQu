package com.wenqu.ai.service.quota;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.mapper.ApiKeyMapper;
import com.wenqu.ai.mapper.OpenApiCallStatMapper;
import com.wenqu.ai.mapper.QuotaCounterMapper;
import com.wenqu.ai.model.ApiKey;
import com.wenqu.ai.quota.QuotaCounterService;
import com.wenqu.ai.quota.QuotaDimension;
import com.wenqu.ai.quota.QuotaPolicyResolver;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.util.TenantContext;
import com.wenqu.ai.vo.quota.QuotaDenialVo;
import com.wenqu.ai.vo.quota.QuotaOverviewVo;
import com.wenqu.ai.vo.quota.QuotaSubjectUsageVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/** 配额总览：租户聚合 + 各主体当前并发/挂起占用与上限来源 + 近 7 天 429 拒绝次数。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class QuotaOverviewService {

    private final QuotaCounterMapper counterMapper;
    private final ApiKeyMapper apiKeyMapper;
    private final OpenApiCallStatMapper callStatMapper;
    private final QuotaPolicyResolver policyResolver;

    public QuotaOverviewVo overview(String requestedTenant) {
        String tenantId = resolveTenant(requestedTenant);
        return TenantContext.as(tenantId, () -> build(tenantId));
    }

    private QuotaOverviewVo build(String tenantId) {
        Map<String, int[]> usage = new LinkedHashMap<>();
        int[] tenantUsage = new int[2];
        collectUsage(QuotaDimension.CONCURRENCY_RUN, 0, usage, tenantUsage);
        collectUsage(QuotaDimension.SUSPENDED_RUN, 1, usage, tenantUsage);

        int tenantConcLimit = effective(QuotaDimension.CONCURRENCY_RUN, "tenant", tenantId, tenantId).limit();
        int tenantSuspLimit = effective(QuotaDimension.SUSPENDED_RUN, "tenant", tenantId, tenantId).limit();

        List<QuotaSubjectUsageVo> subjects = new ArrayList<>();
        for (Map.Entry<String, int[]> e : usage.entrySet()) {
            int sep = e.getKey().indexOf('|');
            String type = e.getKey().substring(0, sep);
            String id = e.getKey().substring(sep + 1);
            int[] u = e.getValue();
            QuotaPolicyResolver.Effective conc = effective(QuotaDimension.CONCURRENCY_RUN, type, id, tenantId);
            QuotaPolicyResolver.Effective susp = effective(QuotaDimension.SUSPENDED_RUN, type, id, tenantId);
            subjects.add(new QuotaSubjectUsageVo(type, id, u[0], conc.limit(), conc.source(),
                    u[1], susp.limit(), susp.source()));
        }
        return new QuotaOverviewVo(tenantId, tenantUsage[0], tenantConcLimit,
                tenantUsage[1], tenantSuspLimit, subjects, denied7d());
    }

    /** 429 拒绝明细（近 N 天，默认 7；最长 30）：按本租户 API Key 调用台账聚合。 */
    public List<QuotaDenialVo> denials(String requestedTenant, int days) {
        String tenantId = resolveTenant(requestedTenant);
        int span = Math.max(1, Math.min(30, days <= 0 ? 7 : days));
        return TenantContext.as(tenantId, () -> buildDenials(span));
    }

    private List<QuotaDenialVo> buildDenials(int days) {
        List<QuotaDenialVo> out = new ArrayList<>();
        List<ApiKey> keys = apiKeyMapper.selectList(null);
        if (keys == null || keys.isEmpty()) {
            return out;
        }
        Map<String, String> names = new HashMap<>();
        List<String> keyIds = new ArrayList<>();
        for (ApiKey k : keys) {
            keyIds.add(k.getId());
            names.put(k.getId(), k.getName() == null ? k.getId() : k.getName());
        }
        keyIds.add("");
        LocalDate since = LocalDate.now().minusDays(days - 1L);
        for (Map<String, Object> row : callStatMapper.denials(keyIds, since)) {
            String keyId = str(row.get("k"));
            out.add(new QuotaDenialVo(str(row.get("d")), keyId,
                    keyId.isEmpty() ? "—" : names.getOrDefault(keyId, keyId),
                    str(row.get("e")), str(row.get("r")), num(row.get("calls"))));
        }
        return out;
    }

    private void collectUsage(String dimension, int slot, Map<String, int[]> usage, int[] tenantUsage) {
        for (Map<String, Object> row : counterMapper.listAllByDimension(dimension)) {
            String type = str(row.get("st"));
            String id = str(row.get("si"));
            int used = num(row.get("used"));
            if (QuotaCounterService.TYPE_TENANT.equals(type)) {
                tenantUsage[slot] = used;
                continue;
            }
            if (QuotaCounterService.TYPE_PARENT_RUN.equals(type) || type.isEmpty()) {
                continue;
            }
            usage.computeIfAbsent(type + "|" + id, k -> new int[2])[slot] = used;
        }
    }

    private QuotaPolicyResolver.Effective effective(String dimension, String type, String id, String tenantId) {
        int platform = policyResolver.platformRunLimit(dimension, type);
        return policyResolver.effectiveRun(dimension, type, id, tenantId, platform);
    }

    /** 近 7 天 429 拒绝：按本租户 API Key 调用台账统计（无 Key 时 0）。 */
    private long denied7d() {
        try {
            List<ApiKey> keys = apiKeyMapper.selectList(null);
            if (keys == null || keys.isEmpty()) {
                return 0L;
            }
            List<String> keyIds = new ArrayList<>();
            for (ApiKey k : keys) {
                keyIds.add(k.getId());
            }
            keyIds.add("");
            long denied = 0L;
            for (Map<String, Object> row : callStatMapper.statuses(keyIds, LocalDate.now().minusDays(7))) {
                if (row.get("s") instanceof Number s && s.intValue() == 429) {
                    denied += num(row.get("calls"));
                }
            }
            return denied;
        } catch (Exception e) {
            log.debug("[QUOTA] 近 7 天拒绝统计失败（不影响总览）: {}", e.getMessage());
            return 0L;
        }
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

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }

    private static int num(Object o) {
        return o instanceof Number n ? n.intValue() : 0;
    }
}
