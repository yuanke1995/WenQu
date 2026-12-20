package com.wenqu.ai.vo.session;

import io.swagger.v3.oas.annotations.media.Schema;

/** 工作区授权根目录。 */
@Schema(description = "工作区授权根目录")
public record SessionWorkspaceRootVo(
        @Schema(description = "显示别名") String alias,
        @Schema(description = "绝对路径") String path,
        @Schema(description = "是否为主根目录（新建文件默认落这里）") boolean primary) {
}
