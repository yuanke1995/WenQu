package com.wenqu.ai.vo.sandbox;

import io.swagger.v3.oas.annotations.media.Schema;

/** 沙盒内执行代码的结果。 */
@Schema(description = "沙盒内执行代码的结果")
public record SandboxRunResultVo(
        @Schema(description = "进程退出码") int exitCode,
        @Schema(description = "标准输出与标准错误（已合并）") String output,
        @Schema(description = "输出是否被截断") boolean truncated,
        @Schema(description = "执行耗时（毫秒）") long elapsedMs) {
}
