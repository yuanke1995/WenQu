package com.wenqu.ai.vo.session;

import io.swagger.v3.oas.annotations.media.Schema;

/** 两侧进程能力。 */
@Schema(description = "本机与沙盒两侧的进程能力状态")
public record SessionProcSidesVo(
        @Schema(description = "本机执行器侧") SessionProcSideVo local,
        @Schema(description = "云端沙盒侧") SessionProcSideVo sandbox) {
}
