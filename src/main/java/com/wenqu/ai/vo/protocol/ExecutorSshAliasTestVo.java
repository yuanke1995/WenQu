package com.wenqu.ai.vo.protocol;

import io.swagger.v3.oas.annotations.media.Schema;

/** 执行器 OpenSSH 别名测试结果。 */
@Schema(description = "执行器 OpenSSH 别名测试结果。")
public record ExecutorSshAliasTestVo(
        @Schema(description = "终态输出")
        Object output,
        @Schema(description = "退出码")
        Object exitCode
) {
}
