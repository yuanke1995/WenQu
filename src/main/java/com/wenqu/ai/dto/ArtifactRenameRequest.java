package com.wenqu.ai.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 产物显示名重命名请求。 */
@Schema(description = "产物重命名请求")
@Data
public class ArtifactRenameRequest  {
    @Schema(description = "显示名（不含扩展名；空白=恢复原文件名）")
    private String displayName;
}
