package com.wenqu.ai.vo.project;

import io.swagger.v3.oas.annotations.media.Schema;

/** 工作区授权根目录。 */
@Schema(description = "工作区授权根目录")
public record WorkspaceRootVo(
        @Schema(description = "根目录记录 ID") String id,
        @Schema(description = "显示别名（虚拟路径的第一段）") String alias,
        @Schema(description = "绝对路径") String path,
        @Schema(description = "是否为主根目录（新建文件与工作区记忆落这里）") boolean primary) {
}
