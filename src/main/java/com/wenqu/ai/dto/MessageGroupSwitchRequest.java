package com.wenqu.ai.dto;
import lombok.Data;
/** 消息分支切换请求。 */
@Data
public class MessageGroupSwitchRequest {
    private Object messageId;
    private Object delta;
}
