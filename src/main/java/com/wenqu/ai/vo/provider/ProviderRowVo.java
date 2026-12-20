package com.wenqu.ai.vo.provider;

import java.time.LocalDateTime;

/**
 * 供应商列表行（管理界面）。
 * <p>凭据永不出服务端：{@code apiKey} 不在本视图里，只有 {@code apiKeyMasked}；
 * 额度与核验状态由列表页直接展示，不另开接口。
 */
public record ProviderRowVo(
        String id,
        String name,
        String icon,
        String baseUrl,
        String apiKeyMasked,
        String completionsPath,
        String embeddingsPath,
        String apiType,
        boolean enabled,
        String remark,
        Integer sortOrder,
        String ownerUid,
        boolean manageable,
        String quotaStatus,
        boolean quotaBlocked,
        String quotaMessage,
        LocalDateTime quotaCheckedAt,
        LocalDateTime lastVerifiedAt,
        Integer lastVerifyMs,
        String verifyStatus,
        String verifyMessage,
        java.util.List<ProviderModelBriefVo> modelBriefs,
        int modelCount,
        java.util.Map<String, Integer> typeCounts,
        ProviderUsageVo usage7d,
        int refCount) {

    /** 填充用量与停用引用数（列表查询后由调用方补齐，其余字段不变）。 */
    public ProviderRowVo withUsageAndRef(long calls, int refCount) {
        return new ProviderRowVo(id, name, icon, baseUrl, apiKeyMasked, completionsPath, embeddingsPath,
                apiType, enabled, remark, sortOrder, ownerUid, manageable, quotaStatus, quotaBlocked,
                quotaMessage, quotaCheckedAt, lastVerifiedAt, lastVerifyMs, verifyStatus, verifyMessage,
                modelBriefs, modelCount, typeCounts, new ProviderUsageVo(calls), refCount);
    }
}
