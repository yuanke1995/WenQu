package com.wenqu.ai.service.ops;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.quota.QuotaDimension;
import com.wenqu.ai.quota.QuotaErrorSupport;
import com.wenqu.ai.quota.QuotaPolicyResolver;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.util.RedisUtil;
import com.wenqu.ai.util.TenantContext;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 接口限流（速率维度）。
 * <p>
 * - 主路径：Redis <b>令牌桶</b>（Lua 原子执行：容量=limit，按 limit/窗口 每秒回填，跨副本统一；D9）。
 *   桶键为 {@code wenqu:ratelimit:tb:桶名 : 租户段 : 身份段 : w:窗口秒}；身份段由
 *   {@code QuotaSubjectResolver} 给（API Key → {@code api_key:{keyId}}、登录用户 → {@code user:{uid}}、游客 → ip）。
 *   令牌桶消灭固定窗口的边界 2× 突发，且回填语义与 Redis 不可用时的本进程 Bucket4j 降级一致。
 * - 上限与窗口走 {@link QuotaPolicyResolver}：主体覆盖 → 租户覆盖 → 平台默认（ConfigService 热更）。
 * - 通过/拒绝都写 {@code X-Quota-*} 响应头；超限抛 BizException(429)，并在请求上登记维度与重试秒数，
 *   供全局异常处理器补 v1 错误体字段与 {@code Retry-After} 头。
 * - <b>Redis 不可用不再放行</b>：降级到本进程 Bucket4j 令牌桶并照样拒绝超额。
 *   跨副本合计会比配置值宽（每副本各限一份），但不会不限；孤儿键（无 TTL）在下一次访问时补设过期。
 * - 安全型 IP 桶（login/apply 等）不是配额维度：维度为 null，只走平台默认，不读覆盖策略。
 *
 * @author yuanke
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RateLimitService {

    private static final String PREFIX = "wenqu:ratelimit:tb:";
    /** 窗口长度默认值（秒）：ratelimit.windowSeconds 可配 */
    private static final int WINDOW_SECONDS_DEFAULT = 60;
    /** 降级令牌桶按身份缓存，空闲 10 分钟回收（身份基数无上限，靠 Guava 的过期策略兜住内存） */
    private static final long LOCAL_BUCKET_IDLE_MINUTES = 10;
    /** 降级状态日志的节流（毫秒）——Redis 长时间不可用时不要每请求刷一行 */
    private static final long DEGRADED_LOG_INTERVAL_MS = 60_000;

    /** 只读窗口快照（/v1/me 自检与管理端视图）：不消耗令牌。 */
    public record Window(int limit, int windowSeconds, long used, long remaining,
                         long resetAfterSeconds, String source) {
    }

    private final RedisUtil redisUtil;
    private final ConfigService configService;
    private final QuotaPolicyResolver policyResolver;

    /**
     * 令牌桶脚本（原子）：返回 {@code allowed|remaining|retry|reset}。
     * <p>容量=limit、回填=limit/window 每秒；键用独立前缀和 Hash 存储（避免与旧固定窗口 String 键的 WRONGTYPE 冲突）；
     * TTL=2×窗口保证空闲桶自动回收。reset=恢复到满额所需秒数（令牌桶没有「到点归零」）。
     */
    private static final DefaultRedisScript<String> TOKEN_BUCKET = new DefaultRedisScript<>(
            "local cap = tonumber(ARGV[1]) "
                    + "local win = tonumber(ARGV[2]) "
                    + "local now = tonumber(ARGV[3]) "
                    + "local data = redis.call('HMGET', KEYS[1], 't', 'ts') "
                    + "local tokens = tonumber(data[1]) "
                    + "local ts = tonumber(data[2]) "
                    + "if tokens == nil then tokens = cap; ts = now end "
                    + "local refill = cap / win "
                    + "local elapsed = now - ts "
                    + "if elapsed < 0 then elapsed = 0 end "
                    + "tokens = tokens + elapsed * refill "
                    + "if tokens > cap then tokens = cap end "
                    + "local allowed = 0 "
                    + "if tokens >= 1 then tokens = tokens - 1; allowed = 1 end "
                    + "redis.call('HSET', KEYS[1], 't', tostring(tokens), 'ts', tostring(now)) "
                    + "redis.call('EXPIRE', KEYS[1], math.ceil(win * 2)) "
                    + "local remaining = math.floor(tokens) "
                    + "local retry = 0 "
                    + "if allowed == 0 then retry = math.ceil((1 - tokens) / refill) end "
                    + "local reset = math.ceil((cap - tokens) / refill) "
                    + "if reset < 0 then reset = 0 end "
                    + "return allowed .. '|' .. remaining .. '|' .. retry .. '|' .. reset",
            String.class);

    private final Cache<String, Bucket> degradedBuckets = CacheBuilder.newBuilder()
            .expireAfterAccess(LOCAL_BUCKET_IDLE_MINUTES, TimeUnit.MINUTES)
            .maximumSize(20000)
            .build();
    private final java.util.concurrent.atomic.AtomicLong lastDegradedLog = new java.util.concurrent.atomic.AtomicLong();
    /** Redis 是否可用（运维可见性：不可用时限流按单副本令牌桶降级） */
    private volatile boolean redisAvailable = true;

    /** 限流窗口（秒），设置页可配 */
    private int windowSeconds() {
        return Math.max(1, configService.getInt("ratelimit.windowSeconds", WINDOW_SECONDS_DEFAULT));
    }

    /**
     * 校验限流，超限抛 BizException(429)
     *
     * @param bucket   限流桶名（chat / embedding / retrieval / kbWrite / workflowRun / upload / share-read）
     * @param identity 限流主体身份（{@code api_key:xxx} / {@code user:uid} / {@code ip:x.x.x.x}）
     */
    public void checkRateLimit(String bucket, String identity) {
        boolean enabled = configService.getBoolean("ratelimit.enabled");
        log.debug("[RateLimit] check bucket={} identity={} enabled={}", bucket, identity, enabled);
        if (!enabled) {
            return;
        }
        enforce(bucket, identity);
    }

    /**
     * 不受 {@code ratelimit.enabled} 总闸控制的强制限流：登录/首次初始化这类即使总开关关闭也必须
     * 防爆破的入口走这里（默认按 IP 20 次/分钟；桶配额可用 {@code ratelimit.loginPerMinute} 覆盖）。
     */
    public void checkRateLimitAlways(String bucket, String identity) {
        enforce(bucket, identity);
    }

    /** 只读当前令牌桶快照（不消耗令牌）；Redis 不可用或读取异常返回 null。 */
    public Window inspect(String bucket, String identity) {
        Effective eff = effective(bucket, identity);
        if (eff.limit() <= 0) {
            return new Window(0, eff.windowSeconds(), 0, 0, 0, eff.source());
        }
        String key = PREFIX + poolOf(bucket, identity, eff.windowSeconds());
        try {
            Map<String, String> data = redisUtil.hashEntries(key);
            double cap = eff.limit();
            double tokens = cap;
            if (data != null && !data.isEmpty()) {
                Double t = parseDouble(data.get("t"));
                Double ts = parseDouble(data.get("ts"));
                if (t != null && ts != null) {
                    double refill = cap / eff.windowSeconds();
                    double elapsed = Math.max(0, nowSeconds() - ts);
                    tokens = Math.min(cap, t + elapsed * refill);
                }
            }
            long remaining = (long) Math.floor(tokens);
            long used = Math.max(0, eff.limit() - remaining);
            long reset = (long) Math.ceil((cap - tokens) / (cap / eff.windowSeconds()));
            return new Window(eff.limit(), eff.windowSeconds(), used, remaining, Math.max(0, reset), eff.source());
        } catch (Exception e) {
            log.debug("[RateLimit] inspect 失败 bucket={} identity={}: {}", bucket, identity, e.getMessage());
            return null;
        }
    }

    private void enforce(String bucket, String identity) {
        Effective eff = effective(bucket, identity);
        String dimension = QuotaDimension.rateDimensionOf(bucket);
        if (eff.limit() <= 0) {
            return; // 0 或负数 = 该桶不限流
        }
        int limit = eff.limit();
        int window = eff.windowSeconds();
        String pool = poolOf(bucket, identity, window);
        String key = PREFIX + pool;
        LimitCtx ctx = new LimitCtx(bucket, identity, pool, limit, window, dimension);
        TokenBucketResult result;
        try {
            String raw = redisUtil.execute(TOKEN_BUCKET, List.of(key),
                    String.valueOf(limit), String.valueOf(window), String.valueOf(nowSeconds()));
            result = TokenBucketResult.parse(raw);
            markRedisUp();
        } catch (Exception e) {
            enforceDegraded(ctx, e);
            return;
        }
        if (!result.allowed()) {
            deny(ctx, result.retrySeconds(), result.remaining());
        }
        QuotaErrorSupport.writeHeaders(dimension, limit, result.remaining(), epochPlus(result.resetSeconds()));
    }

    private void enforceDegraded(LimitCtx c, Exception cause) {
        markRedisDown(cause);
        // fail-closed：降级到本进程令牌桶，超额照样拒
        long waitSeconds = degradedBucket(c.pool(), c.limit(), c.window()).tryConsume(1)
                ? 0 : refillSeconds(c.limit(), c.window());
        if (waitSeconds > 0) {
            QuotaErrorSupport.markRateLimited(c.dimension(), waitSeconds);
            QuotaErrorSupport.writeHeaders(c.dimension(), c.limit(), 0, epochPlus(waitSeconds));
            QuotaErrorSupport.writeRetryAfter(waitSeconds);
            log.info("[RateLimit] 降级期触发限流 bucket={} identity={}（Redis 不可用，按本进程令牌桶拒绝）",
                    c.bucket(), c.identity());
            throw new BizException(429, messageOf(c.bucket(), waitSeconds));
        }
    }

    private void deny(LimitCtx c, long retrySeconds, long count) {
        QuotaErrorSupport.markRateLimited(c.dimension(), retrySeconds);
        QuotaErrorSupport.writeHeaders(c.dimension(), c.limit(), 0, epochPlus(retrySeconds));
        QuotaErrorSupport.writeRetryAfter(retrySeconds);
        log.info("[RateLimit] 触发限流 bucket={} identity={} count={}/{}",
                c.bucket(), c.identity(), count, c.limit());
        throw new BizException(429, messageOf(c.bucket(), retrySeconds));
    }

    /** 平台默认上限（供总览/设置预览读取；与 enforce 用同一套配置键与兜底值）。 */
    public int platformLimitOf(String bucket) {
        return configService.getInt("ratelimit." + bucket + "PerMinute", defaultLimit(bucket));
    }

    /** 平台默认窗口（秒）。 */
    public int baseWindowSeconds() {
        return windowSeconds();
    }

    private Effective effective(String bucket, String identity) {
        int platformLimit = platformLimitOf(bucket);
        int baseWindow = windowSeconds();
        QuotaPolicyResolver.Effective eff = policyResolver.effectiveRate(
                bucket, identity, TenantContext.current(), platformLimit, baseWindow);
        int window = eff.windowSeconds() > 0 ? eff.windowSeconds() : baseWindow;
        return new Effective(eff.limit(), window, eff.source());
    }

    /** Redis 当前是否可用（不可用时限流按单副本令牌桶降级） */
    public boolean isRedisAvailable() {
        return redisAvailable;
    }

    /**
     * 租户分池段：同一个办公网出口 IP 可以同时站着两家客户，不分池就是一家的流量能刷挂另一家的额度。
     * <p> SYSTEM 与未绑定线程<b>不带</b>这一段——它们落共享桶，而键名里少一段也正是「这条线程没绑租户」的可见痕迹，
     * 比悄悄并进 default 池好查（与 {@code TenantContext.current()} 不兜底的口径一致）。
     */
    private static String tenantSegment() {
        String t = TenantContext.current();
        return t == null ? "" : "t:" + t + ":";
    }

    private static String poolOf(String bucket, String identity, int window) {
        return bucket + ":" + tenantSegment() + identity + ":w:" + window;
    }

    private static long epochPlus(long seconds) {
        return System.currentTimeMillis() / 1000L + Math.max(0, seconds);
    }

    private static double nowSeconds() {
        return System.currentTimeMillis() / 1000.0;
    }

    private static Double parseDouble(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Double.parseDouble(raw.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String messageOf(String bucket, long retrySeconds) {
        return labelOf(bucket) + "请求过于频繁，请 " + retrySeconds + " 秒后重试";
    }

    private static String labelOf(String bucket) {
        return switch (bucket) {
            case "chat" -> "对话";
            case "embedding" -> "向量";
            case "retrieval" -> "检索";
            case "kbWrite" -> "知识库写入";
            case "workflowRun" -> "工作流触发";
            case "upload" -> "上传";
            case "share-read" -> "分享读取";
            default -> "";
        };
    }

    /** 降级令牌桶：容量＝窗口配额，按 limit/window 匀速回填（Bucket4j 的 greedy 语义）；key 就是 Redis 那条池键，两路口径要同池 */
    private Bucket degradedBucket(String key, int limit, int windowSeconds) {
        try {
            return degradedBuckets.get(key, () -> Bucket.builder()
                    .addLimit(Bandwidth.builder().capacity(limit)
                            .refillGreedy(limit, Duration.ofSeconds(windowSeconds))
                            .build())
                    .build());
        } catch (Exception e) {
            // 建桶本身不该失败，真失败时按「拒」处理比放行安全
            throw new BizException(429, "服务繁忙，请稍后重试");
        }
    }

    /** 距下次可用令牌还要多久（给用户一个可等的数，而不是干巴巴一句「稍后」） */
    private long refillSeconds(int limit, int windowSeconds) {
        return Math.max(1, Math.round((double) windowSeconds / Math.max(1, limit)));
    }

    private void markRedisDown(Exception e) {
        long now = System.currentTimeMillis();
        long last = lastDegradedLog.get();
        if ((redisAvailable || now - last >= DEGRADED_LOG_INTERVAL_MS) && lastDegradedLog.compareAndSet(last, now)) {
            redisAvailable = false;
            log.error("[RateLimit] Redis 不可用，限流降级为本进程令牌桶（超额仍拒绝，跨副本合计会比配置值宽）: {}",
                    e.getMessage());
        }
    }

    private void markRedisUp() {
        if (!redisAvailable) {
            redisAvailable = true;
            degradedBuckets.invalidateAll();
            log.info("[RateLimit] Redis 已恢复，限流回到跨副本统一窗口");
        }
    }

    private int defaultLimit(String bucket) {
        return switch (bucket) {
            case "chat" -> 10;
            case "upload" -> 10;
            case "embedding" -> 60;
            case "retrieval" -> 60;
            case "kbWrite" -> 10;
            case "workflowRun" -> 10;
            // 免登录的公开写入端点：不能沿用「未知桶 30/分钟」的通用兜底——那是给登录用户用的量级，
            // 对一个没有登录态、谁都能打的入口来说太宽
            case "apply" -> 5;
            // 申请材料上传同样免登录且落盘，按更紧的 5/分钟限制（配合单份 8MB、每单最多 5 份）
            case "apply-material" -> 5;
            // 游客分享的读端点与 chat 分桶：分享页一次打开要连打 4~5 个读接口，独立 30/分钟
            case "share-read" -> 30;
            // 登录/首次初始化：无论限流总闸是否开启都生效，按 IP 防口令爆破与初始化接口刷量
            case "login" -> 20;
            default -> 30;
        };
    }

    private record Effective(int limit, int windowSeconds, String source) {
    }

    private record LimitCtx(String bucket, String identity, String pool, int limit,
                            int window, String dimension) {
    }

    /** Lua 令牌桶返回值：{@code allowed|remaining|retry|reset}（秒）。 */
    private record TokenBucketResult(boolean allowed, long remaining, long retrySeconds, long resetSeconds) {
        static TokenBucketResult parse(String raw) {
            if (raw == null) {
                throw new IllegalStateException("Redis 令牌桶返回空");
            }
            String[] p = raw.split("\\|");
            if (p.length < 4) {
                throw new IllegalStateException("Redis 令牌桶返回格式异常: " + raw);
            }
            return new TokenBucketResult("1".equals(p[0]), parseLong(p[1]), parseLong(p[2]), parseLong(p[3]));
        }

        private static long parseLong(String raw) {
            try {
                return Long.parseLong(raw.trim());
            } catch (NumberFormatException e) {
                throw new IllegalStateException("Redis 令牌桶返回数字异常: " + raw, e);
            }
        }
    }
}
