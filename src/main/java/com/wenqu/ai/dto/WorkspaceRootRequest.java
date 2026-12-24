package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 工作区源文件夹项：绝对路径 + 可选显示别名。 */
@Data
@Schema(description = "工作区根目录项")
public class WorkspaceRootRequest {
    @Schema(description = "绝对路径")
    private String path;
    @Schema(description = "显示别名（空=用路径末段）")
    private String alias;
}
