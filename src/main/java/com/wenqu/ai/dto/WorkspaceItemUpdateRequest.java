package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 更新工作区事项请求（传才改）。 */
@Data
@Schema(description = "更新工作区事项请求")
public class WorkspaceItemUpdateRequest {
    @Schema(description = "事项标题")
    private String title;
    @Schema(description = "备注")
    private String note;
    @Schema(description = "状态（如 open/done）")
    private String status;
    @Schema(description = "关联会话 ID")
    private String sessionId;
}
