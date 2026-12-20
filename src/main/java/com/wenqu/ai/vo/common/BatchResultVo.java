package com.wenqu.ai.vo.common;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 批量操作结果：成功 id 清单 + 逐条失败原因（部分成功是批量的固有语义）。 */
@Schema(description = "批量操作结果（部分成功是批量的固有语义）")
public record BatchResultVo(
        @Schema(description = "成功条目 ID 清单") List<String> succeeded,
        @Schema(description = "逐条失败原因") List<BatchFailureVo> failed) {
}
