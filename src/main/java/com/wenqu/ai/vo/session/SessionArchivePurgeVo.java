package com.wenqu.ai.vo.session;

import io.swagger.v3.oas.annotations.media.Schema;

/** 归档会话永久删除结果。 */
@Schema(description = "归档会话永久删除结果")
public record SessionArchivePurgeVo(
        @Schema(description = "实际永久删除的会话条数") int deleted) {
}
