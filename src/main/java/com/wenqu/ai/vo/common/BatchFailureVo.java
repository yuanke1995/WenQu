package com.wenqu.ai.vo.common;

import io.swagger.v3.oas.annotations.media.Schema;

/** 批量操作中的单条失败记录（id/name/error）。 */
@Schema(description = "批量操作中的单条失败记录")
public record BatchFailureVo(
        @Schema(description = "失败条目 ID") String id,
        @Schema(description = "失败条目名称（拿不到时用 id 前缀兜底）") String name,
        @Schema(description = "失败原因") String error) {
}
