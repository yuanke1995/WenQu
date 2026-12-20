package com.wenqu.ai.vo.serviceaccount;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;

/**
 * 服务账号行（实体全字段）。
 * <p>{@code tokenHash} 是令牌摘要而非明文，与改造前一致随行下发（前端不使用）；
 * 令牌明文只在新建/轮换时出现一次，见 {@link ServiceAccountCreatedVo}。
 */
@Schema(description = "服务账号行（实体全字段）")
public record ServiceAccountVo(
        @Schema(description = "服务账号 ID") String id,
        @Schema(description = "所属租户 ID") String tenantId,
        @Schema(description = "名称") String name,
        @Schema(description = "说明") String description,
        @Schema(description = "令牌摘要（哈希；前端不使用）") String tokenHash,
        @Schema(description = "状态：1=启用 0=停用") Integer status,
        @Schema(description = "令牌过期时刻（null=长期有效）") LocalDateTime expireAt,
        @Schema(description = "创建人 uid") String createdBy,
        @Schema(description = "创建时刻") LocalDateTime createTime,
        @Schema(description = "更新时刻") LocalDateTime updateTime) {
}
