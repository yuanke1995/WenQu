package com.wenqu.ai.vo.ops;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 批量强制下线结果。 */
@Schema(description = "批量强制下线结果")
public record OpsBatchForceLogoutVo(
        @Schema(description = "成功下线账号数") int successCount,
        @Schema(description = "失败账号数") int failCount,
        @Schema(description = "逐条失败原因（账号 + 原因）") List<String> errors) {
}
