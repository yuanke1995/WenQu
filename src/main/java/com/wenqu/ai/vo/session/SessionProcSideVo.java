package com.wenqu.ai.vo.session;

import io.swagger.v3.oas.annotations.media.Schema;

/** 某一侧（本机/沙盒）的进程能力状态。 */
@Schema(description = "某一侧（本机/沙盒）的进程能力状态")
public record SessionProcSideVo(
        @Schema(description = "该侧是否适用于本会话") boolean applicable,
        @Schema(description = "该侧当前是否可用") boolean available,
        @Schema(description = "不可用原因码（可用时为 null）") String reason,
        @Schema(description = "给用户看的说明（可用时为 null）") String message) {
}
