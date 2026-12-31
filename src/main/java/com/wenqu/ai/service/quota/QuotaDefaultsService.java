package com.wenqu.ai.service.quota;

import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;
import com.wenqu.ai.quota.QuotaCounterService;
import com.wenqu.ai.quota.QuotaDimension;
import com.wenqu.ai.quota.QuotaPolicyResolver;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.ops.RateLimitService;
import com.wenqu.ai.vo.quota.QuotaDefaultRowVo;
import lombok.RequiredArgsConstructor;

/** 平台默认配额一览（速率 / 并发 / 挂起 / 分享游客额度）：总览与设置预览共用，热更即读。 */
@Service
@RequiredArgsConstructor
public class QuotaDefaultsService {

    private static final List<String> RATE_BUCKETS = List.of(
            "chat", "embedding", "retrieval", "kbWrite", "workflowRun", "upload", "share-read");

    private final RateLimitService rateLimitService;
    private final QuotaPolicyResolver policyResolver;
    private final ConfigService configService;

    public List<QuotaDefaultRowVo> platformDefaults() {
        List<QuotaDefaultRowVo> rows = new ArrayList<>();
        int win = rateLimitService.baseWindowSeconds();
        for (String bucket : RATE_BUCKETS) {
            rows.add(new QuotaDefaultRowVo(QuotaDimension.rateDimensionOf(bucket), null,
                    rateLimitService.platformLimitOf(bucket), win));
        }
        for (String t : List.of("user", "api_key", "system", "tenant")) {
            rows.add(new QuotaDefaultRowVo(QuotaDimension.CONCURRENCY_RUN, t,
                    policyResolver.platformRunLimit(QuotaDimension.CONCURRENCY_RUN, t), null));
        }
        rows.add(new QuotaDefaultRowVo(QuotaDimension.CONCURRENCY_CHILD, QuotaCounterService.TYPE_PARENT_RUN,
                policyResolver.childMaxPerParent(), null));
        for (String t : List.of("api_key", "tenant")) {
            rows.add(new QuotaDefaultRowVo(QuotaDimension.CONCURRENCY_WORKFLOW, t,
                    policyResolver.platformRunLimit(QuotaDimension.CONCURRENCY_WORKFLOW, t), null));
        }
        for (String t : List.of("user", "api_key", "system", "share", "tenant")) {
            rows.add(new QuotaDefaultRowVo(QuotaDimension.SUSPENDED_RUN, t,
                    policyResolver.platformRunLimit(QuotaDimension.SUSPENDED_RUN, t), null));
        }
        rows.add(new QuotaDefaultRowVo(QuotaDimension.ALLOWANCE_SHARE_TURNS, "share",
                configService.getInt("share.guestDailyTurns", 0), null));
        rows.add(new QuotaDefaultRowVo(QuotaDimension.ALLOWANCE_SHARE_TURNS, "visitor",
                configService.getInt("share.guestDailyTurnsPerVisitor", 0), null));
        rows.add(new QuotaDefaultRowVo(QuotaDimension.ALLOWANCE_SHARE_TOKENS, "share",
                configService.getInt("share.guestDailyTokens", 0), null));
        return rows;
    }
}
