package com.wenqu.ai.vo.session;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;
import java.util.Map;

/**
 * 会话进程清单。
 * <p>行内字段属于执行器/沙盒侧协议（{@code tag/side/sessionId/command/roots/pids/ports/elapsedSec/startedAt/own/killable}），
 * 由设备端决定，服务端不重写形状，故保持动态行；两侧能力状态与是否可用是本侧契约，已 VO 化。
 */
@Schema(description = "会话进程清单（本机执行器与云端沙盒两侧）")
public record SessionProcListVo(
        @Schema(description = "是否至少有一侧可用") boolean available,
        @Schema(description = "运行中的进程行（字段见执行器/沙盒进程协议，按已运行秒数倒序）")
        List<Map<String, Object>> procs,
        @Schema(description = "两侧能力状态") SessionProcSidesVo sides) {
}
