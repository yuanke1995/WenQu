package com.wenqu.ai.service.model;

import java.util.Locale;

/**
 * 模型调用失败文案的公共信号判据：超时 / 连不上（额度与限流见 {@link ModelQuotaGuard}）。
 * <p>GoalErrorClass 与 AgentxRunFailure 共用这一份关键词表，避免两处各自维护漂移。
 */
public final class ModelFailureSignals {

    private static final String[] TIMEOUT_TEXTS = {
            "timeout", "timed out", "retries exhausted"
    };

    private static final String[] UNREACHABLE_TEXTS = {
            "connect", "unreachable", "dns", "connection refused", "connection reset",
            "temporarily unavailable", "overloaded", "502", "503", "504"
    };

    private ModelFailureSignals() {
    }

    public static boolean isTimeoutText(String raw) {
        return containsAny(raw, TIMEOUT_TEXTS);
    }

    /** 限流（含额度排除：额度问题优先由 {@link ModelQuotaGuard#isQuotaText} 判）。 */
    public static boolean isRateLimited(String raw) {
        if (raw == null || raw.isBlank()){ return false; }
        if (ModelQuotaGuard.isRateLimitedText(raw)){ return true; }
        String lower = raw.toLowerCase(Locale.ROOT);
        return lower.contains("429") || raw.contains("限流") || raw.contains("频率");
    }

    /** 额度不足/套餐到期（统一委托额度守卫）。 */
    public static boolean isQuota(String raw) {
        return ModelQuotaGuard.isQuotaText(raw);
    }

    public static boolean isUnreachableText(String raw) {
        return containsAny(raw, UNREACHABLE_TEXTS);
    }

    private static boolean containsAny(String raw, String[] keys) {
        if (raw == null || raw.isBlank()){ return false; }
        String lower = raw.toLowerCase(Locale.ROOT);
        for (String k : keys) {
            if (lower.contains(k)){ return true; }
        }
        return false;
    }
}
