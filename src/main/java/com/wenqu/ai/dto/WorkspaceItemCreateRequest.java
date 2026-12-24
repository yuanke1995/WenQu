package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 新增工作区事项请求。 */
@Data
@Schema(description = "新增工作区事项请求")
public class WorkspaceItemCreateRequest {
    @Schema(description = "事项标题")
    private String title;
    @Schema(description = "备注")
    private String note;
    @Schema(description = "关联会话 ID（空=不关联）")
    private String sessionId;
}
