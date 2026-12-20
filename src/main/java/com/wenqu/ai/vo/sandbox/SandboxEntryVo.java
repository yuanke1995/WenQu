package com.wenqu.ai.vo.sandbox;

import io.swagger.v3.oas.annotations.media.Schema;

/** 沙盒目录条目。 */
@Schema(description = "沙盒目录条目")
public record SandboxEntryVo(
        @Schema(description = "容器内绝对路径") String path,
        @Schema(description = "是否是目录") boolean isDir,
        @Schema(description = "字节数（目录为 0）") long size) {
}
