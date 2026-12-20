package com.wenqu.ai.vo.session;

import io.swagger.v3.oas.annotations.media.Schema;

/** 会话待办清单（结构由智能体的 todo 工具决定，故按原样透出）。 */
@Schema(description = "会话待办清单（结构由待办工具产出决定，原样透出；null=这一轮没有待办）")
public record SessionTodosVo(
        @Schema(description = "待办清单文档（原样透出，前端自行解析）") Object todos) {
}
