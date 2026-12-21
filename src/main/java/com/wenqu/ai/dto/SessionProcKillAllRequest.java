package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 停止会话全部后台进程请求。 */
@Data
@Schema(description = "停止会话全部进程请求")
public class SessionProcKillAllRequest {
    @Schema(description = "会话 ID")
    private Object sessionId;
    @Schema(description = "侧别：local=本机 sandbox=沙盒")
    private Object side;
}
