package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 停止会话后台进程树请求。 */
@Data
@Schema(description = "停止单个进程请求")
public class SessionProcKillRequest {
    @Schema(description = "会话 ID")
    private Object sessionId;
    @Schema(description = "侧别：local=本机 sandbox=沙盒")
    private Object side;
    @Schema(description = "进程标识")
    private Object tag;
}
