package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 产物移动到工作区请求。 */
@Schema(description = "产物移动工作区请求")
@Data
public class ArtifactWorkspaceRequest  {
    @Schema(description = "目标工作区 ID（空串或 __none__=摘掉归属）")
    private String workspaceId;
}
