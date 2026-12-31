package com.wenqu.ai.service.quota;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import com.wenqu.ai.mapper.ApiKeyMapper;
import com.wenqu.ai.mapper.OpenApiCallStatMapper;
import com.wenqu.ai.mapper.QuotaCounterMapper;
import com.wenqu.ai.mapper.QuotaPolicyMapper;
import com.wenqu.ai.model.ApiKey;
import com.wenqu.ai.model.QuotaPolicy;
import com.wenqu.ai.quota.QuotaCounterService;
import com.wenqu.ai.quota.QuotaDimension;
import com.wenqu.ai.quota.QuotaPolicyResolver;
import com.wenqu.ai.service.ops.RateLimitService;
import com.wenqu.ai.vo.quota.QuotaSubjectUsageVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 主体用量：并发 / 挂起计数行 + 租户下 API Key 与策略主体 + rate.chat 令牌桶快照 + 近 30 天调用。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class QuotaSubjectUsageService {

    private final QuotaCounterMapper counterMapper;
    private final QuotaPolicyMapper policyMapper;
    private final ApiKeyMapper apiKeyMapper;
    private final OpenApiCallStatMapper callStatMapper;
    private final QuotaPolicyResolver policyResolver;
    private final RateLimitService rateLimitService;
    private final QuotaSubjectLabelService labelService;

    /** 租户聚合占用与各主体用量。 */
    public record SubjectUsage(int tenantConcurrencyUsed, int tenantSuspendedUsed,
                               List<QuotaSubjectUsageVo> subjects) {
    }

    public SubjectUsage usageOf(String tenantId) {
        Map<String, SubjectAcc> subjects = new LinkedHashMap<>();
        int[] tenantUsage = new int[2];
        collectUsage(QuotaDimension.CONCURRENCY_RUN, 0, subjects, tenantUsage);
        collectUsage(QuotaDimension.SUSPENDED_RUN, 1, subjects, tenantUsage);
        collectPolicySubjects(tenantId, subjects);
        Map<String, Long> calls30d = collectApiKeySubjects(subjects);
        List<QuotaSubjectUsageVo> vos = new ArrayList<>();
        for (SubjectAcc acc : subjects.values()) {
            vos.add(toSubjectVo(acc, tenantId, calls30d));
        }
        return new SubjectUsage(tenantUsage[0], tenantUsage[1], vos);
    }

    private void collectUsage(String dimension, int slot, Map<String, SubjectAcc> usage, int[] tenantUsage) {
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
            usage.computeIfAbsent(type + "|" + id, k -> new SubjectAcc(type, id)).set(slot, used);
        }
    }

    private void collectPolicySubjects(String tenantId, Map<String, SubjectAcc> subjects) {
        List<QuotaPolicy> policies = policyMapper.listByTenant(tenantId);
        if (policies == null) {
            return;
        }
        for (QuotaPolicy p : policies) {
            if (p.getSubjectType() == null || "tenant".equals(p.getSubjectType())) {
                continue;
            }
            subjects.computeIfAbsent(p.getSubjectType() + "|" + p.getSubjectId(),
                    k -> new SubjectAcc(p.getSubjectType(), p.getSubjectId()));
        }
    }

    /** 租户下全部 API Key 视为主体（即便当前没有活跃 Run，也要能看速率与 30 天用量）。 */
    private Map<String, Long> collectApiKeySubjects(Map<String, SubjectAcc> subjects) {
        List<ApiKey> keys = apiKeyMapper.selectList(null);
        if (keys == null || keys.isEmpty()) {
            return Map.of();
        }
        List<String> keyIds = new ArrayList<>();
        for (ApiKey k : keys) {
            keyIds.add(k.getId());
            SubjectAcc acc = subjects.computeIfAbsent("api_key|" + k.getId(),
                    k2 -> new SubjectAcc("api_key", k.getId()));
            acc.name = k.getName();
            acc.prefix = k.getKeyPrefix();
        }
        Map<String, Long> out = new HashMap<>();
        try {
            for (Map<String, Object> row : callStatMapper.callsByKey(keyIds, LocalDate.now().minusDays(29))) {
                out.put(str(row.get("k")), (long) num(row.get("calls")));
            }
        } catch (Exception e) {
            log.debug("[QUOTA] 近 30 天调用统计失败（不影响总览）: {}", e.getMessage());
        }
        return out;
    }

    private QuotaSubjectUsageVo toSubjectVo(SubjectAcc acc, String tenantId, Map<String, Long> calls30d) {
        QuotaPolicyResolver.Effective conc = effective(QuotaDimension.CONCURRENCY_RUN, acc.type, acc.id, tenantId);
        QuotaPolicyResolver.Effective susp = effective(QuotaDimension.SUSPENDED_RUN, acc.type, acc.id, tenantId);
        RateInfo rate = rateChatOf(acc, tenantId);
        long calls = "api_key".equals(acc.type) ? calls30d.getOrDefault(acc.id, 0L) : 0L;
        QuotaSubjectLabelService.SubjectLabel label = subjectLabel(acc);
        return new QuotaSubjectUsageVo(acc.type, acc.id, label == null ? null : label.name(),
                label == null ? null : label.prefix(), acc.conc, conc.limit(), conc.source(),
                acc.susp, susp.limit(), susp.source(),
                rate.used, rate.limit, rate.windowSeconds, rate.source, calls);
    }

    private QuotaSubjectLabelService.SubjectLabel subjectLabel(SubjectAcc acc) {
        if ("api_key".equals(acc.type)) {
            return acc.name == null ? null : new QuotaSubjectLabelService.SubjectLabel(acc.name, acc.prefix);
        }
        return labelService.resolve(acc.type, acc.id);
    }

    private RateInfo rateChatOf(SubjectAcc acc, String tenantId) {
        String identity = acc.type + ":" + acc.id;
        RateLimitService.Window w = rateLimitService.inspect("chat", identity);
        if (w != null) {
            return new RateInfo((int) w.used(), w.limit(), w.windowSeconds(), w.source());
        }
        QuotaPolicyResolver.Effective eff = policyResolver.effectiveRate("chat", identity, tenantId,
                rateLimitService.platformLimitOf("chat"), rateLimitService.baseWindowSeconds());
        return new RateInfo(0, eff.limit(), eff.windowSeconds(), eff.source());
    }

    private QuotaPolicyResolver.Effective effective(String dimension, String type, String id, String tenantId) {
        int platform = policyResolver.platformRunLimit(dimension, type);
        return policyResolver.effectiveRun(dimension, type, id, tenantId, platform);
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }

    private static int num(Object o) {
        return o instanceof Number n ? n.intValue() : 0;
    }

    private static final class SubjectAcc {
        private final String type;
        private final String id;
        private String name;
        private String prefix;
        private int conc;
        private int susp;

        private SubjectAcc(String type, String id) {
            this.type = type;
            this.id = id;
        }

        private void set(int slot, int used) {
            if (slot == 0) {
                conc = used;
            } else {
                susp = used;
            }
        }
    }

    private record RateInfo(int used, int limit, Integer windowSeconds, String source) {
    }
}
