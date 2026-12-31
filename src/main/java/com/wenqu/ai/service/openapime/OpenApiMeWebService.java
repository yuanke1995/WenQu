package com.wenqu.ai.service.openapime;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Service;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.config.SecurityConfig;
import com.wenqu.ai.mapper.ApiKeyMapper;
import com.wenqu.ai.mapper.UsageLogMapper;
import com.wenqu.ai.model.ApiKey;
import com.wenqu.ai.openapi.OpenApiRegistry;
import com.wenqu.ai.quota.QuotaCounterService;
import com.wenqu.ai.quota.QuotaDimension;
import com.wenqu.ai.quota.QuotaPolicyResolver;
import com.wenqu.ai.quota.QuotaSubject;
import com.wenqu.ai.run.RunPrincipal;
import com.wenqu.ai.service.auth.ApiKeyService;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.ops.RateLimitService;
import com.wenqu.ai.util.TenantContext;
import com.wenqu.ai.vo.protocol.OpenApiMeLimitsVo;
import com.wenqu.ai.vo.protocol.OpenApiMeQuotaVo;
import com.wenqu.ai.vo.protocol.OpenApiMeUsageVo;
import com.wenqu.ai.vo.protocol.OpenApiMeVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/** API Key 自检视图：能力范围、发问身份、限流与近 30 天用量。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OpenApiMeWebService {

    private static final int USAGE_WINDOW_DAYS = 30;

    private final ApiKeyMapper apiKeyMapper;
    private final UsageLogMapper usageLogMapper;
    private final ConfigService configService;
    private final RateLimitService rateLimitService;
    private final QuotaPolicyResolver quotaPolicyResolver;
    private final QuotaCounterService quotaCounterService;

    public OpenApiMeVo me(HttpServletRequest request) {
        String keyId = (String) request.getAttribute(SecurityConfig.ATTR_API_KEY_ID);
        if (keyId == null || keyId.isBlank()) {
            throw new BizException(401, "此端点只接受 API Key 凭据（X-Api-Key 或 Authorization: Bearer sk-…）；"
                    + "请在「个人设置 → API 密钥」签发后重试");
        }
        ApiKey key = apiKeyMapper.selectById(keyId);
        if (key == null) {
            throw new BizException(401, "API Key 记录已不存在，请在「个人设置 → API 密钥」重新签发");
        }
        List<String> scopes = ApiKeyService.parseScopes(key.getScopes());
        return new OpenApiMeVo(key.getName(), key.getKeyPrefix(), scopes,
                key.getActAsUid() == null ? key.getCreatedBy() : key.getActAsUid(),
                "issuer", "Key 恒以签发人本人身份发问，不支持指定其他代表账号",
                key.getExpireAt() == null ? null : key.getExpireAt().toString(),
                limits(), usage30d(keyId), OpenApiRegistry.PREFIX + "openapi.json",
                quotasFor(keyId, key));
    }

    /** Key 的配额自检行（/v1/me 与个人 API 密钥页只读视图共用同一口径）。 */
    public List<OpenApiMeQuotaVo> quotasFor(String keyId, ApiKey key) {
        List<OpenApiMeQuotaVo> out = new ArrayList<>();
        String identity = QuotaSubject.apiKey(keyId).identity();
        out.add(rateQuota(QuotaDimension.RATE_CHAT, "chat", identity));
        out.add(rateQuota(QuotaDimension.RATE_EMBEDDING, "embedding", identity));
        out.add(rateQuota(QuotaDimension.RATE_RETRIEVAL, "retrieval", identity));
        out.add(rateQuota(QuotaDimension.RATE_KB_WRITE, "kbWrite", identity));
        out.add(rateQuota(QuotaDimension.RATE_WORKFLOW_RUN, "workflowRun", identity));
        out.add(rateQuota(QuotaDimension.RATE_UPLOAD, "upload", identity));
        String tenantId = tenantOf(key);
        out.add(runQuota(QuotaDimension.CONCURRENCY_RUN, tenantId, keyId));
        out.add(workflowQuota(tenantId, keyId));
        out.add(runQuota(QuotaDimension.SUSPENDED_RUN, tenantId, keyId));
        return out;
    }

    private OpenApiMeQuotaVo workflowQuota(String tenantId, String keyId) {
        int platform = quotaPolicyResolver.platformRunLimit(QuotaDimension.CONCURRENCY_WORKFLOW, RunPrincipal.API_KEY);
        QuotaPolicyResolver.Effective eff = quotaPolicyResolver.effectiveRun(
                QuotaDimension.CONCURRENCY_WORKFLOW, RunPrincipal.API_KEY, keyId, tenantId, platform);
        int used = quotaCounterService.used(tenantId, RunPrincipal.API_KEY, keyId, QuotaDimension.CONCURRENCY_WORKFLOW);
        long remaining = eff.limit() <= 0 ? 0 : Math.max(0, eff.limit() - used);
        return new OpenApiMeQuotaVo(QuotaDimension.CONCURRENCY_WORKFLOW, eff.limit(), null, used, remaining, null,
                eff.source());
    }

    private OpenApiMeQuotaVo rateQuota(String dimension, String bucket, String identity) {
        RateLimitService.Window w = rateLimitService.inspect(bucket, identity);
        if (w == null) {
            return new OpenApiMeQuotaVo(dimension, 0, null, 0, 0, null, "unavailable");
        }
        String resetAt = w.resetAfterSeconds() > 0
                ? Instant.ofEpochSecond(Instant.now().getEpochSecond() + w.resetAfterSeconds()).toString()
                : null;
        return new OpenApiMeQuotaVo(dimension, w.limit(), w.windowSeconds(), w.used(), w.remaining(),
                resetAt, w.source());
    }

    private OpenApiMeQuotaVo runQuota(String dimension, String tenantId, String keyId) {
        int platform = quotaPolicyResolver.platformRunLimit(dimension, RunPrincipal.API_KEY);
        QuotaPolicyResolver.Effective eff = quotaPolicyResolver.effectiveRun(
                dimension, RunPrincipal.API_KEY, keyId, tenantId, platform);
        int used = quotaCounterService.used(tenantId, RunPrincipal.API_KEY, keyId, dimension);
        long remaining = eff.limit() <= 0 ? 0 : Math.max(0, eff.limit() - used);
        return new OpenApiMeQuotaVo(dimension, eff.limit(), null, used, remaining, null, eff.source());
    }

    private static String tenantOf(ApiKey key) {
        String t = TenantContext.current();
        if (t != null && !t.isBlank()) {
            return t;
        }
        t = TenantContext.resolveFor(key.getCreatedBy());
        return t == null || t.isBlank() ? TenantContext.DEFAULT_TENANT : t;
    }

    private OpenApiMeLimitsVo limits() {
        return new OpenApiMeLimitsVo(
                configService.getBoolean("ratelimit.enabled", false),
                configService.getInt("ratelimit.windowSeconds", 60),
                configService.getInt("ratelimit.chatPerMinute", 10),
                configService.getInt("ratelimit.embeddingPerMinute", 60),
                "限流按「桶 + 租户 + 账号/IP」分桶，不是单把 Key 独占额度；0 表示该桶不限流");
    }

    private OpenApiMeUsageVo usage30d(String keyId) {
        try {
            Map<String, Object> row = usageLogMapper.statOneApiKeyUsage(
                    keyId, LocalDateTime.now().minusDays(USAGE_WINDOW_DAYS));
            return new OpenApiMeUsageVo(true,
                    row == null ? 0L : number(row.get("c")),
                    row == null ? 0L : number(row.get("t")), null);
        } catch (Exception e) {
            log.warn("[API-KEY] /v1/me 用量聚合失败 key={}: {}", keyId, e.getMessage());
            return new OpenApiMeUsageVo(false, null, null, "用量台账暂不可查，本次自检不代表 0 次调用");
        }
    }

    private static long number(Object o) {
        return o instanceof Number n ? n.longValue() : 0L;
    }
}
