package com.wenqu.ai.vo.session;

import io.swagger.v3.oas.annotations.media.Schema;

/** 批量删除会话结果。 */
@Schema(description = "批量删除会话结果")
public record SessionBatchDeleteVo(
        @Schema(description = "实际删除的会话条数") int deleted) {
}
