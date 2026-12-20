package com.wenqu.ai.vo.session;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.Map;

/** 侧栏会话行标记用的进程实况（会话→进程树数）。 */
@Schema(description = "各会话运行中的进程树数量（侧栏标记用）")
public record SessionProcLiveVo(
        @Schema(description = "会话 ID → 进程树数量（只含有进程的会话）") Map<String, Integer> sessions,
        @Schema(description = "结果是否可能不全（某一侧读取失败或设备超限时为 true）") boolean partial) {
}
