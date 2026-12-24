package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 保存工作区文件文本请求。 */
@Data
@Schema(description = "写工作区文件请求")
public class WorkspaceFileContentRequest {
    @Schema(description = "相对路径")
    private String path;
    @Schema(description = "文件内容")
    private String content;
}
