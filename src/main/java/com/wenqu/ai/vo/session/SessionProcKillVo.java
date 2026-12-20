package com.wenqu.ai.vo.session;

import io.swagger.v3.oas.annotations.media.Schema;

/** 停止进程结果（单个或全部）。 */
@Schema(description = "停止进程结果")
public record SessionProcKillVo(
        @Schema(description = "是否找到了这棵进程树") boolean found,
        @Schema(description = "成功停止的进程数") int killed,
        @Schema(description = "停止后仍在运行的进程数") int remaining) {
}
