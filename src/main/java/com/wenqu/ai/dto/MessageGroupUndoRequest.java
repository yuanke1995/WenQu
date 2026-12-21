package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 撤销删除消息分支请求。 */
@Schema(description = "撤销消息分组切换请求")
@Data
public class MessageGroupUndoRequest  {
    @Schema(description = "消息 ID")
    private Object messageId;
}
