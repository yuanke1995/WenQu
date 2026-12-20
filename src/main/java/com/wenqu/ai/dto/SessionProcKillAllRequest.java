package com.wenqu.ai.dto;
import lombok.Data;
/** 停止会话全部后台进程请求。 */
@Data
public class SessionProcKillAllRequest {
    private Object sessionId;
    private Object side;
}
