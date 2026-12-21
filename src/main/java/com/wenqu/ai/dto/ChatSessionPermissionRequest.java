package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 会话权限档设置请求。 */
@Schema(description = "会话级权限档位请求")
@Data
public class ChatSessionPermissionRequest  {
    @Schema(description = "权限档位码：research/standard/autonomous（空串=清除，回到跟随智能体）")
    private Object preset;
}
