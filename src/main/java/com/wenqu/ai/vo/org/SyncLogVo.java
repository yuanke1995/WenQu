package com.wenqu.ai.vo.org;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;

/** 目录同步任务日志行。 */
@Schema(description = "目录同步任务日志行")
public record SyncLogVo(
        @Schema(description = "日志 ID") String id,
        @Schema(description = "所属租户 ID") String tenantId,
        @Schema(description = "同步来源类型") String sourceType,
        @Schema(description = "同步来源 ID（认证源 ID）") String sourceId,
        @Schema(description = "新建成员数") Integer usersCreated,
        @Schema(description = "更新成员数") Integer usersUpdated,
        @Schema(description = "停用成员数") Integer usersDisabled,
        @Schema(description = "同步状态") String status,
        @Schema(description = "明细说明") String detail,
        @Schema(description = "发生时刻") LocalDateTime createTime) {
}
