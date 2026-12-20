package com.wenqu.ai.dto;
import lombok.Data;
/** 停止会话后台进程树请求。 */
@Data
public class SessionProcKillRequest {
    private Object sessionId;
    private Object side;
    private Object tag;
}
