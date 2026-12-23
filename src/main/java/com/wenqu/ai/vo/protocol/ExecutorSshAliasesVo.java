package com.wenqu.ai.vo.protocol;

import io.swagger.v3.oas.annotations.media.Schema;

/** 执行器 OpenSSH 别名清单。 */
@Schema(description = "执行器 OpenSSH 别名清单。")
public record ExecutorSshAliasesVo(
        @Schema(description = "别名列表")
        Object aliases,
        @Schema(description = "配置路径")
        Object configPath,
        @Schema(description = "是否存在")
        Object exists
) {
}
