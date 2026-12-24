package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 工作区归档/恢复请求：status=active|archived。 */
@Data
@Schema(description = "工作区状态变更请求")
public class WorkspaceStatusRequest {
    @Schema(description = "目标状态（如 archived=归档）")
    private String status;
}
