package com.wenqu.ai.vo.user;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 批量操作成员的结果。 */
@Schema(description = "批量操作成员的结果（逐条独立成败）")
public record UserBatchVo(
        @Schema(description = "成功处理的 uid") List<String> succeeded,
        @Schema(description = "失败明细") List<UserBatchFailureVo> failed) {
}
