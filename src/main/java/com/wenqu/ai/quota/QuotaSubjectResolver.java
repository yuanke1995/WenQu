package com.wenqu.ai.quota;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import com.wenqu.ai.config.SecurityConfig;
import com.wenqu.ai.util.RequestUser;

/**
 * 配额主体解析：所有限流 / 并发入口共用这一处，替代各处手写的 {@code user:{uid}}。
 *
 * <p>解析规则：当前请求带 API Key（{@code ai.apiKeyId} 请求属性）→ {@code api_key:{keyId}}；
 * 否则有真实登录身份 → {@code user:{uid}}；无有效身份（SYSTEM 线程）→ {@code null}，
 * 由调用方决定回落到 IP 维度（不静默并进某个用户桶）。
 */
public final class QuotaSubjectResolver {

    private QuotaSubjectResolver() {
    }

    /** 从当前 HTTP 请求解析配额主体；API Key 优先于登录身份。无有效身份返回 null。 */
    public static QuotaSubject currentRequest() {
        return of(apiKeyIdOfCurrentRequest(), RequestUser.uid());
    }

    /** 当前请求的速率桶身份；无有效身份返回 null，调用方回落 IP 维度。 */
    public static String rateIdentity() {
        QuotaSubject subject = currentRequest();
        return subject == null ? null : subject.identity();
    }

    /** 显式给出 Key id 与用户 uid 的速率桶身份；无有效身份返回 null。 */
    public static String rateIdentity(String apiKeyId, String uid) {
        QuotaSubject subject = of(apiKeyId, uid);
        return subject == null ? null : subject.identity();
    }

    /**
     * 速率桶身份（API Key 优先，否则 {@code user:{uid}}）；无有效 uid 时回落到 {@code user:{uid}} 原样拼接。
     * <p>给「调用方已保证带登录身份或 Key 身份」的端点用（避免每个方法多一层判空分支）。
     */
    public static String rateIdentityOrUser(String apiKeyId, String uid) {
        QuotaSubject subject = of(apiKeyId, uid);
        return subject == null ? "user:" + uid : subject.identity();
    }

    /** 主体解析：Key id 非空归 api_key；否则有效用户 uid 归 user；SYSTEM / 空返回 null。 */
    public static QuotaSubject of(String apiKeyId, String uid) {
        if (apiKeyId != null && !apiKeyId.isBlank()) {
            return QuotaSubject.apiKey(apiKeyId.trim());
        }
        if (uid != null && !uid.isBlank() && !RequestUser.SYSTEM.equals(uid)) {
            return QuotaSubject.user(uid);
        }
        return null;
    }

    private static String apiKeyIdOfCurrentRequest() {
        RequestAttributes attrs = RequestContextHolder.getRequestAttributes();
        if (!(attrs instanceof ServletRequestAttributes sra)) {
            return null;
        }
        HttpServletRequest request = sra.getRequest();
        Object keyId = request == null ? null : request.getAttribute(SecurityConfig.ATTR_API_KEY_ID);
        return keyId == null ? null : String.valueOf(keyId);
    }
}
