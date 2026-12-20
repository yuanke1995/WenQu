package com.wenqu.ai.vo.session;

import io.swagger.v3.oas.annotations.media.Schema;

/** 新建会话结果（复用空会话时返回的仍是同一条）。 */
@Schema(description = "新建会话结果")
public record SessionNewVo(
        @Schema(description = "会话 ID（可直接用于后续问答）") String sessionId) {
}
