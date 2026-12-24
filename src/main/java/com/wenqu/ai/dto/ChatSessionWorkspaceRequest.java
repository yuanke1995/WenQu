package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 会话移动工作区请求。 */
@Schema(description = "会话移动工作区请求")
@Data
public class ChatSessionWorkspaceRequest  {
    @Schema(description = "目标工作区 ID（空串=摘掉归属）")
    private String workspaceId;
}
