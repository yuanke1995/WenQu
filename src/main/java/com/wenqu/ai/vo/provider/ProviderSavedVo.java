package com.wenqu.ai.vo.provider;

import com.wenqu.ai.model.Provider;

import java.time.LocalDateTime;

/**
 * 新建 / 更新供应商的返回（实体全量，含密文 apiKey 字段位）。
 * <p>刻意保持与改造前 `Provider` 实体序列化逐键一致：{@code apiKey} 键存在（值为密文），
 * 由前端忽略；本视图不额外脱敏，避免改变既有契约。
 */
public record ProviderSavedVo(
        String id,
        String name,
        String icon,
        String baseUrl,
        String apiKey,
        String completionsPath,
        String embeddingsPath,
        String apiType,
        Integer enabled,
        String remark,
        Integer sortOrder,
        String createdBy,
        String ownerUid,
        String quotaStatus,
        String quotaMessage,
        String quotaModelId,
        LocalDateTime quotaCheckedAt,
        LocalDateTime lastVerifiedAt,
        Integer lastVerifyMs,
        String verifyStatus,
        String verifyMessage,
        LocalDateTime createTime,
        LocalDateTime updateTime) {

    /** 从实体映射。 */
    public static ProviderSavedVo from(Provider p) {
        if (p == null) return null;
        return new ProviderSavedVo(
                p.getId(),
                p.getName(),
                p.getIcon(),
                p.getBaseUrl(),
                p.getApiKey(),
                p.getCompletionsPath(),
                p.getEmbeddingsPath(),
                p.getApiType(),
                p.getEnabled(),
                p.getRemark(),
                p.getSortOrder(),
                p.getCreatedBy(),
                p.getOwnerUid(),
                p.getQuotaStatus(),
                p.getQuotaMessage(),
                p.getQuotaModelId(),
                p.getQuotaCheckedAt(),
                p.getLastVerifiedAt(),
                p.getLastVerifyMs(),
                p.getVerifyStatus(),
                p.getVerifyMessage(),
                p.getCreateTime(),
                p.getUpdateTime());
    }
}
