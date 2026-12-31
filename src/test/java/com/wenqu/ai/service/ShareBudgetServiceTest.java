package com.wenqu.ai.service;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.quota.QuotaPolicyResolver;
import com.wenqu.ai.service.chat.ShareBudgetService;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.util.RedisUtil;

/**
 * 分享游客额度闸判定核：分享/访客轮次上限、token 上限、Redis 故障 fail-closed。
 * Redis 用 Mockito 假件，不起上下文。
 */
class ShareBudgetServiceTest {

    private RedisUtil redisUtil;
    private ConfigService config;
    private QuotaPolicyResolver resolver;

    @BeforeEach
    void setUp() {
        redisUtil = mock(RedisUtil.class);
        config = mock(ConfigService.class);
        resolver = mock(QuotaPolicyResolver.class);
        when(resolver.effectiveAllowance(anyString(), any(), any(), org.mockito.ArgumentMatchers.anyInt()))
                .thenAnswer(inv -> new QuotaPolicyResolver.Effective(
                        inv.getArgument(3), 0, QuotaPolicyResolver.SOURCE_PLATFORM));
        // 出厂默认 0=不限制；这里显式给有限值测「设了限额时」的闸判定
        when(config.getInt("share.guestDailyTurns", 0)).thenReturn(2);
        when(config.getInt("share.guestDailyTurnsPerVisitor", 0)).thenReturn(1);
        when(config.getLong("share.guestDailyTokens", 0L)).thenReturn(10L);
    }

    @Test
    @DisplayName("分享级轮次超限：429")
    void rejectsWhenShareTurnsExceeded() {
        // 第 1 次分享级计数 1，访客级 1；第 2 次分享级 2（未超），访客级 2（超 1）→ 拒绝
        when(redisUtil.execute(any(), anyList(), any(Object[].class))).thenReturn(1L, 1L, 2L, 2L);
        ShareBudgetService svc = new ShareBudgetService(redisUtil, config, resolver);
        svc.checkGuestTurn("s1", "visitor:v1");
        assertThatThrownBy(() -> svc.checkGuestTurn("s1", "visitor:v1"))
                .isInstanceOf(BizException.class)
                .hasFieldOrPropertyWithValue("code", 429);
    }

    @Test
    @DisplayName("token 日额度用满：下一轮前 429")
    void rejectsWhenTokensExhausted() {
        when(redisUtil.execute(any(), anyList(), any(Object[].class))).thenReturn(1L, 1L);
        when(redisUtil.getString(anyString())).thenReturn("10");
        ShareBudgetService svc = new ShareBudgetService(redisUtil, config, resolver);
        assertThatThrownBy(() -> svc.checkGuestTurn("s1", "visitor:v1"))
                .isInstanceOf(BizException.class)
                .hasFieldOrPropertyWithValue("code", 429);
    }

    @Test
    @DisplayName("Redis 故障：fail-closed（503，而不是放行）")
    void failsClosedWhenRedisDown() {
        when(redisUtil.execute(any(), anyList(), any(Object[].class))).thenThrow(new RuntimeException("redis down"));
        ShareBudgetService svc = new ShareBudgetService(redisUtil, config, resolver);
        assertThatThrownBy(() -> svc.checkGuestTurn("s1", "visitor:v1"))
                .isInstanceOf(BizException.class)
                .hasFieldOrPropertyWithValue("code", 503);
    }

    @Test
    @DisplayName("addTokens：当日 token 累加失败不影响主链路")
    void addTokensBestEffort() {
        when(redisUtil.execute(any(), anyList(), any(Object[].class))).thenThrow(new RuntimeException("redis down"));
        ShareBudgetService svc = new ShareBudgetService(redisUtil, config, resolver);
        svc.addTokens("s1", 5); // 不抛
    }
}
