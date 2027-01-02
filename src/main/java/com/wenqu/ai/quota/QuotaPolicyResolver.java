package com.wenqu.ai.quota;

import java.util.List;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Service;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.wenqu.ai.mapper.QuotaPolicyMapper;
import com.wenqu.ai.model.QuotaPolicy;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.util.TenantContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 配额策略解析：平台默认（ConfigService 热更）→ 租户覆盖 → 主体覆盖，稀疏继承。
 *
 * <p>覆盖策略来自 {@code c_ai_quota_policy}，按租户整表缓存 30 秒（写策略时本节点主动失效；
 * 多副本最长 30 秒收敛）。平台默认的读取仍然走 {@link ConfigService}，保存即生效。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class QuotaPolicyResolver {

    public static final String SOURCE_SUBJECT = "subject";
    public static final String SOURCE_TENANT = "tenant";
    public static final String SOURCE_PLATFORM = "platform";

    /** 有效上限；{@code limit<=0} 表示该层不限。 */
    public record Effective(int limit, int windowSeconds, String source) {
    }

    private static final int POLICY_CACHE_SECONDS = 30;

    private final QuotaPolicyMapper policyMapper;
    private final ConfigService configService;

    private final Cache<String, List<QuotaPolicy>> tenantCache = CacheBuilder.newBuilder()
            .expireAfterWrite(POLICY_CACHE_SECONDS, TimeUnit.SECONDS)
            .maximumSize(2000)
            .build();

    /** 写策略后清该租户缓存（本节点立即生效，其它节点最长 30 秒）。 */
    public void invalidate(String tenantId) {
        if (tenantId != null && !tenantId.isBlank()) {
            tenantCache.invalidate(tenantId);
        }
    }

    public void invalidateAll() {
        tenantCache.invalidateAll();
    }

    /**
     * 速率维度的有效上限：主体覆盖 → 租户覆盖 → 平台默认。
     *
     * @param bucket        限流桶名（chat / embedding / retrieval / kbWrite / workflowRun / upload / share-read）
     * @param identity      速率桶身份（{@code api_key:xxx} / {@code user:uid} / {@code share:id} / {@code ip:...}）
     * @param tenantId      当前租户（空则直接走平台默认）
     * @param platformLimit 平台默认上限（调用方从 ConfigService 取，<=0=不限）
     * @param platformWindow 平台默认窗口（秒）
     */
    public Effective effectiveRate(String bucket, String identity, String tenantId,
                                   int platformLimit, int platformWindow) {
        String dimension = QuotaDimension.rateDimensionOf(bucket);
        if (dimension == null || isBlank(tenantId)) {
            return new Effective(platformLimit, platformWindow, SOURCE_PLATFORM);
        }
        SubjectKey key = SubjectKey.of(identity);
        QuotaPolicy subject = key == null ? null : find(tenantId, key.type(), key.id(), dimension);
        if (subject != null) {
            return new Effective(subject.getLimitValue(),
                    windowOf(subject, platformWindow), SOURCE_SUBJECT);
        }
        QuotaPolicy tenant = find(tenantId, "tenant", tenantId, dimension);
        if (tenant != null) {
            return new Effective(tenant.getLimitValue(),
                    windowOf(tenant, platformWindow), SOURCE_TENANT);
        }
        return new Effective(platformLimit, platformWindow, SOURCE_PLATFORM);
    }

    /**
     * 并发 / 挂起维度的有效上限：主体覆盖 → 租户覆盖（subjectId=tenantId）→ 平台默认。
     * 入参传的是「要判定的主体」；判定租户聚合层时传 type=tenant、id=tenantId。
     */
    public Effective effectiveRun(String dimension, String subjectType, String subjectId,
                                  String tenantId, int platformLimit) {
        if (isBlank(tenantId)) {
            return new Effective(platformLimit, 0, SOURCE_PLATFORM);
        }
        if (subjectType != null && subjectId != null && !"tenant".equals(subjectType)) {
            QuotaPolicy subject = find(tenantId, subjectType, subjectId, dimension);
            if (subject != null) {
                return new Effective(subject.getLimitValue(), 0, SOURCE_SUBJECT);
            }
        }
        QuotaPolicy tenant = find(tenantId, "tenant", tenantId, dimension);
        if (tenant != null) {
            return new Effective(tenant.getLimitValue(), 0, SOURCE_TENANT);
        }
        return new Effective(platformLimit, 0, SOURCE_PLATFORM);
    }

    /**
     * 周期用量额度（allowance.*，如分享游客日轮次 / token）：主体覆盖 → 租户覆盖 → 平台默认。
     * 分享场景主体类型为 share，主体 ID = shareId。
     */
    public Effective effectiveAllowance(String dimension, String shareId, String tenantId, int platformLimit) {
        if (isBlank(tenantId)) {
            return new Effective(platformLimit, 0, SOURCE_PLATFORM);
        }
        QuotaPolicy subject = isBlank(shareId) ? null : find(tenantId, "share", shareId, dimension);
        if (subject != null) {
            return new Effective(subject.getLimitValue(), 0, SOURCE_SUBJECT);
        }
        QuotaPolicy tenant = find(tenantId, "tenant", tenantId, dimension);
        if (tenant != null) {
            return new Effective(tenant.getLimitValue(), 0, SOURCE_TENANT);
        }
        return new Effective(platformLimit, 0, SOURCE_PLATFORM);
    }

    /** 平台默认的并发/挂起上限（键 quota.run.maxActive.* / quota.suspended.maxActive.*）。 */
    public int platformRunLimit(String dimension, String subjectType) {
        if (QuotaDimension.CONCURRENCY_CHILD.equals(dimension)) {
            return configService.getInt("quota.run.maxChildrenPerParent", 8);
        }
        if (QuotaDimension.CONCURRENCY_WORKFLOW.equals(dimension)) {
            return "tenant".equals(subjectType)
                    ? configService.getInt("quota.workflow.maxActiveTenant", 512)
                    : configService.getInt("quota.workflow.maxActive", 32);
        }
        if (QuotaDimension.SUSPENDED_RUN.equals(dimension)) {
            return switch (subjectType == null ? "" : subjectType) {
                case "api_key" -> configService.getInt("quota.suspended.maxActive.perApiKey", 32);
                case "system" -> configService.getInt("quota.suspended.maxActive.system", 16);
                case "share" -> configService.getInt("quota.suspended.maxActive.share", 32);
                case "tenant" -> configService.getInt("quota.suspended.maxActive.tenant", 256);
                default -> configService.getInt("quota.suspended.maxActive.user", 8);
            };
        }
        return switch (subjectType == null ? "" : subjectType) {
            case "api_key" -> configService.getInt("quota.run.maxActive.perApiKey", 64);
            case "system" -> configService.getInt("quota.run.maxActive.system", 16);
            case "share" -> configService.getInt("quota.run.maxActive.share", 64);
            case "tenant" -> configService.getInt("quota.run.maxActive.tenant", 512);
            default -> configService.getInt("quota.run.maxActive.user", 8);
        };
    }

    /** 单父轮子轮上限。 */
    public int childMaxPerParent() {
        return configService.getInt("quota.run.maxChildrenPerParent", 8);
    }

    /** 未绑定租户的独立池标识（默认 _unbound）。 */
    public String unboundTenantBucket() {
        String v = configService.get("quota.unboundTenantBucket");
        return isBlank(v) ? "_unbound" : v.trim();
    }

    private QuotaPolicy find(String tenantId, String subjectType, String subjectId, String dimension) {
        if (isBlank(subjectType) || isBlank(subjectId) || isBlank(dimension)) {
            return null;
        }
        for (QuotaPolicy p : policiesOf(tenantId)) {
            if (subjectType.equals(p.getSubjectType())
                    && subjectId.equals(p.getSubjectId())
                    && dimension.equals(p.getDimension())) {
                return p;
            }
        }
        return null;
    }

    private List<QuotaPolicy> policiesOf(String tenantId) {
        List<QuotaPolicy> cached = tenantCache.getIfPresent(tenantId);
        if (cached != null) {
            return cached;
        }
        List<QuotaPolicy> loaded = TenantContext.as(tenantId, () -> {
            List<QuotaPolicy> rows = policyMapper.listByTenant(tenantId);
            return rows == null ? List.<QuotaPolicy>of() : rows;
        });
        tenantCache.put(tenantId, loaded);
        return loaded;
    }

    private static int windowOf(QuotaPolicy policy, int platformWindow) {
        Integer w = policy.getWindowSeconds();
        return w != null && w > 0 ? w : platformWindow;
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    /** 把速率桶身份段（{@code type:id}）拆成策略主体键。 */
    private record SubjectKey(String type, String id) {
        static SubjectKey of(String identity) {
            if (identity == null) {
                return null;
            }
            int idx = identity.indexOf(':');
            if (idx <= 0 || idx >= identity.length() - 1) {
                return null;
            }
            String type = identity.substring(0, idx);
            if (!"user".equals(type) && !"api_key".equals(type) && !"share".equals(type)) {
                return null;
            }
            return new SubjectKey(type, identity.substring(idx + 1));
        }
    }
}
