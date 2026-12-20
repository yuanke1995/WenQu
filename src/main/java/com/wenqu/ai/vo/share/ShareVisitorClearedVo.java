package com.wenqu.ai.vo.share;

import io.swagger.v3.oas.annotations.media.Schema;

/** 游客清除自己会话的结果。 */
@Schema(description = "游客清除自己会话的结果")
public record ShareVisitorClearedVo(
        @Schema(description = "删除的会话条数") int deleted) {
}
