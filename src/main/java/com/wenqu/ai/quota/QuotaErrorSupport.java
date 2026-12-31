package com.wenqu.ai.quota;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import com.wenqu.ai.openapi.OpenApiCallAttr;

/**
 * 429 结构化归因的请求级载体：限流/并发入口把「哪个维度、多少秒后重试」写到当前请求上，
 * 全局异常处理器据此给 v1 错误体补 {@code error.dimension / error.retry_after_seconds} 并加
 * {@code Retry-After} 头，同时把调用台账 429 原因细化为 {@code rate_limited:<dimension>}。
 */
public final class QuotaErrorSupport {

    public static final String ATTR_DIMENSION = "wenqu.quota.dimension";
    public static final String ATTR_RETRY_AFTER = "wenqu.quota.retryAfter";

    private QuotaErrorSupport() {
    }

    /** 记录本次 429 的维度与建议重试秒数（同时打调用台账归因标记）。 */
    public static void markRateLimited(String dimension, long retryAfterSeconds) {
        mark(dimension, retryAfterSeconds, true);
    }

    /** 仅记录头/文案所需的维度与重试秒数（并发 429 等，不改为台账 reason）。 */
    public static void mark(String dimension, long retryAfterSeconds) {
        mark(dimension, retryAfterSeconds, false);
    }

    private static void mark(String dimension, long retryAfterSeconds, boolean markOpenApiAttr) {
        HttpServletRequest req = currentRequest();
        if (req == null) {
            return;
        }
        if (dimension != null && !dimension.isBlank()) {
            req.setAttribute(ATTR_DIMENSION, dimension);
        }
        if (retryAfterSeconds > 0) {
            req.setAttribute(ATTR_RETRY_AFTER, retryAfterSeconds);
        }
        if (markOpenApiAttr) {
            OpenApiCallAttr.mark(dimension == null || dimension.isBlank()
                    ? OpenApiCallAttr.RATE_LIMITED : OpenApiCallAttr.RATE_LIMITED + ":" + dimension);
        }
    }

    public static String dimension(HttpServletRequest req) {
        Object v = req == null ? null : req.getAttribute(ATTR_DIMENSION);
        return v == null ? null : String.valueOf(v);
    }

    public static long retryAfter(HttpServletRequest req) {
        Object v = req == null ? null : req.getAttribute(ATTR_RETRY_AFTER);
        return v instanceof Number n ? n.longValue() : 0L;
    }

    /** 响应头写入（429 与通过时都写；非 Web 上下文静默忽略）。 */
    public static void writeHeaders(String dimension, int limit, long remaining, long resetEpochSeconds) {
        RequestAttributes attrs = RequestContextHolder.getRequestAttributes();
        if (!(attrs instanceof ServletRequestAttributes sra)) {
            return;
        }
        var res = sra.getResponse();
        if (res == null) {
            return;
        }
        if (dimension != null && !dimension.isBlank()) {
            res.setHeader("X-Quota-Dimension", dimension);
        }
        if (limit > 0) {
            res.setHeader("X-Quota-Limit", String.valueOf(limit));
            res.setHeader("X-Quota-Remaining", String.valueOf(Math.max(0, remaining)));
        }
        if (resetEpochSeconds > 0) {
            res.setHeader("X-Quota-Reset", String.valueOf(resetEpochSeconds));
        }
    }

    /** 429 响应头 Retry-After（秒）。 */
    public static void writeRetryAfter(long seconds) {
        RequestAttributes attrs = RequestContextHolder.getRequestAttributes();
        if (!(attrs instanceof ServletRequestAttributes sra)) {
            return;
        }
        if (sra.getResponse() != null && seconds > 0) {
            sra.getResponse().setHeader("Retry-After", String.valueOf(seconds));
        }
    }

    private static HttpServletRequest currentRequest() {
        RequestAttributes attrs = RequestContextHolder.getRequestAttributes();
        if (!(attrs instanceof ServletRequestAttributes sra)) {
            return null;
        }
        return sra.getRequest();
    }
}
