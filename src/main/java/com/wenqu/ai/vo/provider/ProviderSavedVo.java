package com.wenqu.ai.vo.provider;

import io.swagger.v3.oas.annotations.media.Schema;
import com.wenqu.ai.model.Provider;

import java.time.LocalDateTime;

/**
 * 新建 / 更新供应商的返回（实体全量，含密文 apiKey 字段位）。
 * <p>刻意保持与改造前 `Provider` 实体序列化逐键一致：{@code apiKey} 键存在（值为密文），
 * 由前端忽略；本视图不额外脱敏，避免改变既有契约。
 */
@Schema(description = "新建/更新供应商的返回（实体全量）")
public record ProviderSavedVo(
        @Schema(description = "供应商 ID")
        String id,
        @Schema(description = "供应商名称")
        String name,
        @Schema(description = "图标")
        String icon,
        @Schema(description = "网关地址")
        String baseUrl,
        @Schema(description = "API Key 密文（前端忽略该字段）")
        String apiKey,
        @Schema(description = "聊天补全路径覆盖")
        String completionsPath,
        @Schema(description = "向量路径覆盖")
        String embeddingsPath,
        @Schema(description = "协议类型")
        String apiType,
        @Schema(description = "启用状态：1=启用 0=停用")
        Integer enabled,
        @Schema(description = "备注")
        String remark,
        @Schema(description = "排序值")
        Integer sortOrder,
        @Schema(description = "创建人 uid")
        String createdBy,
        @Schema(description = "归属用户 uid")
        String ownerUid,
        @Schema(description = "额度状态：exhausted=额度不足 null=正常")
        String quotaStatus,
        @Schema(description = "额度不足原因")
        String quotaMessage,
        @Schema(description = "触发额度不足的模型名")
        String quotaModelId,
        @Schema(description = "额度状态判定时刻")
        LocalDateTime quotaCheckedAt,
        @Schema(description = "最近一次核验时刻")
        LocalDateTime lastVerifiedAt,
        @Schema(description = "核验往返耗时（毫秒）")
        Integer lastVerifyMs,
        @Schema(description = "核验结果：ok/unreachable/rejected/expired")
        String verifyStatus,
        @Schema(description = "核验失败原因摘要")
        String verifyMessage,
        @Schema(description = "创建时间")
        LocalDateTime createTime,
        @Schema(description = "更新时间")
        LocalDateTime updateTime) {

    /** 从实体映射。 */
    public static ProviderSavedVo from(Provider p) {
        if (p == null){ return null; }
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
