package com.wenqu.ai.service.chat;

import java.time.LocalDate;
import java.util.List;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.quota.QuotaDimension;
import com.wenqu.ai.quota.QuotaPolicyResolver;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.util.RedisUtil;
import com.wenqu.ai.util.TenantContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 分享游客额度闸（第一层）。
 *
 * <p>游客轮次的模型调用由发布者承担（{@code ShareController} 以发布者 uid 装载身份），
 * 分享链接是对外匿名入口——没有分享级与访客级的日上限时，一条公开链接就能把发布者的额度
 * 刷到当天的顶。
 *
 * <p>本闸做<b>轮次</b>上限（分享级 + 访客级双层），跨副本用 Redis 固定窗口（自然日）；
 * shareId 随用量台账贯穿，token 累加也挂在同一层（见 {@code P0必补收敛方案.md} §4.2）。
 *
 * <p>Redis 不可用时 fail-closed：分享页是匿名入口，宁可暂时不可用也不能把额度暴露出去。
 *
 * @author yuanke
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ShareBudgetService {

    private static final String PREFIX = "wenqu:share-budget:";
    private static final long TTL_SECONDS = 26L * 3600L;

    /** 计数 + 首次补过期一步完成：中间异常不会留下无 TTL 的日键 */
    private static final DefaultRedisScript<Long> INCR_WITH_TTL = new DefaultRedisScript<>(
            "local v = redis.call('incrby', KEYS[1], ARGV[1]) "
                    + "if redis.call('ttl', KEYS[1]) < 0 then redis.call('expire', KEYS[1], ARGV[2]) end "
                    + "return v",
            Long.class);
    private static final int DEFAULT_DAILY_TURNS = 0;
    private static final int DEFAULT_DAILY_TURNS_PER_VISITOR = 0;
    private static final long DEFAULT_DAILY_TOKENS = 0L;

    private final RedisUtil redisUtil;
    private final ConfigService configService;
    private final QuotaPolicyResolver quotaPolicyResolver;

    /**
     * 发起一轮游客对话前计数并校验：分享级与访客级任一超限即 429。
     *
     * @param shareId   分享记录 id（c_ai_agent_share.id）
     * @param visitorUid 访客 uid（visitor:xxx，客户端 visitorId 已加前缀）
     */
    public void checkGuestTurn(String shareId, String visitorUid) {
        if (shareId == null || shareId.isBlank()){ return; }
        // allowance 维度统一走 QuotaPolicyResolver：主体（share）覆盖 → 租户覆盖 → 平台默认（share.*，0=关）
        int shareLimit = quotaPolicyResolver.effectiveAllowance(QuotaDimension.ALLOWANCE_SHARE_TURNS,
                shareId, TenantContext.current(),
                configService.getInt("share.guestDailyTurns", DEFAULT_DAILY_TURNS)).limit();
        int visitorLimit = configService.getInt("share.guestDailyTurnsPerVisitor", DEFAULT_DAILY_TURNS_PER_VISITOR);
        long tokenLimit = quotaPolicyResolver.effectiveAllowance(QuotaDimension.ALLOWANCE_SHARE_TOKENS,
                shareId, TenantContext.current(),
                (int) Math.min(Integer.MAX_VALUE,
                        configService.getLong("share.guestDailyTokens", DEFAULT_DAILY_TOKENS)))
                .limit();
        if (shareLimit <= 0 && visitorLimit <= 0 && tokenLimit <= 0){ return; }// 0/负=关闭该层（与限流桶同口径）

        String day = LocalDate.now().toString();
        if (shareLimit > 0) {
            incr("share:" + shareId + ":" + day, shareLimit, "该分享今日游客额度已用完，请明天再试或联系分享者");
        }
        if (visitorLimit > 0 && visitorUid != null && !visitorUid.isBlank()) {
            incr("visitor:" + shareId + ":" + visitorUid + ":" + day, visitorLimit, "你今日的体验次数已用完，请明天再试");
        }
        // 第二层：token 用量（由台账在每笔模型调用后累加），下一轮前在这里拦
        if (tokenLimit > 0) {
            Long used = readTokenUsed(shareId, day);
            if (used != null && used >= tokenLimit) {
                log.info("[SHARE-BUDGET] 分享 token 日额度用满 share={} used={}/{}", shareId, used, tokenLimit);
                throw new BizException(429, "该分享今日游客额度已用完，请明天再试或联系分享者");
            }
        }
    }

    /** 台账在每笔模型调用后回调：把 token 累加到分享的当日计数（best-effort，不影响问答主链路） */
    public void addTokens(String shareId, long tokens) {
        if (shareId == null || shareId.isBlank() || tokens <= 0){ return; }
        long tokenLimit = quotaPolicyResolver.effectiveAllowance(QuotaDimension.ALLOWANCE_SHARE_TOKENS,
                shareId, TenantContext.current(),
                (int) Math.min(Integer.MAX_VALUE,
                        configService.getLong("share.guestDailyTokens", DEFAULT_DAILY_TOKENS)))
                .limit();
        if (tokenLimit <= 0){ return; }
        String key = tokenKey(shareId, LocalDate.now().toString());
        try {
            redisUtil.execute(INCR_WITH_TTL, List.of(key), String.valueOf(tokens), String.valueOf(TTL_SECONDS));
        } catch (Exception e) {
            log.warn("[SHARE-BUDGET] token 累加失败（不影响本轮） share={}: {}", shareId, e.toString());
        }
    }

    private Long readTokenUsed(String shareId, String day) {
        try {
            String v = redisUtil.getString(tokenKey(shareId, day));
            return v == null || v.isBlank() ? 0L : Long.parseLong(v);
        } catch (Exception e) {
            log.warn("[SHARE-BUDGET] token 额度读取失败（按 fail-closed 拒绝） share={}: {}", shareId, e.toString());
            throw new BizException(503, "分享额度暂时无法校验，请稍后重试");
        }
    }

    private static String tokenKey(String shareId, String day) {
        return PREFIX + "tokens:" + shareId + ":" + day;
    }

    private void incr(String key, int limit, String refusal) {
        String k = PREFIX + key;
        try {
            Long count = redisUtil.execute(INCR_WITH_TTL, List.of(k), "1", String.valueOf(TTL_SECONDS));
            if (count == null){ throw new IllegalStateException("Redis 返回空计数"); }
            if (count > limit) {
                log.info("[SHARE-BUDGET] 触发游客日额度 key={} count={}/{}", key, count, limit);
                throw new BizException(429, refusal);
            }
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            // fail-closed：额度校验不可用时不放行匿名入口
            log.warn("[SHARE-BUDGET] 额度校验失败（按 fail-closed 拒绝） key={}: {}", key, e.toString());
            throw new BizException(503, "分享额度暂时无法校验，请稍后重试");
        }
    }
}
