package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 消息分支切换请求。 */
@Data
@Schema(description = "消息分组切换请求")
public class MessageGroupSwitchRequest {
    @Schema(description = "要切换的消息 ID")
    private Object messageId;
    @Schema(description = "切换方向：+1=下一组 -1=上一组")
    private Object delta;
}
